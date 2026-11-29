# Step 2 — member-refund-circuit

## 목표

환불 실행(`ExecuteRefundUseCase`)이 호출 출처가 회원 요청이면 진행 중 전이 전과 환불 이력 조회 전에 승인 서킷의 허락을 받는다. 서킷이 거절하면 결제사를 부르지 않고 환불을 `READY`·시도 번호 0으로 남겨 발송 배치에 맡긴다. 배치 출처는 서킷을 거치지 않는다.

## 관련 문서

- `docs/spec-harness/specs/member-refund-circuit/spec.md` — FR-001~FR-007, Edge Cases, 가정(회원 흐름의 환불은 시도 번호가 0)
- `docs/spec-harness/specs/member-refund-circuit/scenarios.md`
- `docs/spec-harness/specs/member-refund-circuit/architecture.md` — "환불 실행의 허락 흐름", "환불 이력 조회", "로그", "테스트 배치"
- `docs/spec-harness/specs/member-refund-circuit/adr.md` — ADR-L1
- `docs/adr/20261127-pr410-approval-circuit-breaker-only.md`, `docs/adr/20260816-pr305-double-refund-guard-by-history-lookup.md`
- `docs/conventions/logging.md` — "로그 레벨 기준", "레이어별 로그 정책" 표(서킷 상태 전환은 PR#410 그대로)
- `docs/conventions/package-structure.md` — `@Transactional` 위치
- `docs/conventions/testing.md` — 통합·동시성 테스트 작성 방식, mock 사용 원칙
- step 1의 `PgRefundResult.gatewayFault`
- `src/main/java/com/commerce/payment/application/usecase/ExecuteRefundUseCase.java`
- `src/main/java/com/commerce/payment/application/usecase/RequestApprovalUseCase.java` — 같은 허락 흐름(받기·결과 알림·`finally` 반납)을 이미 쓰는 곳
- `src/main/java/com/commerce/payment/application/port/PgCallGuard.java`, `PgCallPermit.java`
- `src/main/java/com/commerce/order/application/usecase/CancelOrderUseCase.java`, `src/main/java/com/commerce/payment/application/usecase/DispatchRefundUseCase.java`
- `src/test/java/com/commerce/payment/application/usecase/RequestApprovalUseCaseCircuitIntegrationTest.java` — 실제 서킷을 운영 값으로 쓰고 테스트마다 초기화하는 방식, 서킷 상태를 직접 만드는 방식
- `src/test/java/com/commerce/payment/application/usecase/ExecuteRefundUseCaseIntegrationTest.java`, `src/test/java/com/commerce/payment/application/usecase/concurrency/`

## 검증 대상

- SCN-001 서킷이 열려 있으면 주문 취소의 환불을 결제사에 보내지 않고, 취소 성공·환불 처리 중으로 답하며 환불은 READY·시도 번호 0으로 남는다 (FR-001, FR-002, FR-003, SC-005)
- SCN-003 서킷 거절로 READY에 남은 환불을 결제사가 정상일 때 발송 배치가 보내 완료한다 (FR-003, SC-003)
- SCN-004 발송 배치와 환불 대사의 환불은 서킷이 열려 있어도 결제사로 나간다 (FR-001)
- SCN-008 회원 흐름의 환불이 결제사 실패로 이어지면 승인 서킷이 열려 다음 승인이 503을 받는다 (FR-001, FR-004)
- SCN-009 반열림에서 회원 흐름의 환불은 시험 호출 자리 하나를 쓰고, 자리가 다 찼으면 결제사를 부르지 않는다 (FR-001, FR-002)
- SCN-010 이미 취소된 주문의 같은 취소 요청은 결제사를 부르지 않고 서킷 허락도 쓰지 않는다 (FR-002)
- SCN-011 회원 흐름과 발송 배치가 같은 환불을 동시에 보내도 결제사 취소는 한 번만 나가고 서킷이 반열림에 갇히지 않는다 (FR-002, FR-005)
- SCN-012 환불 호출·이력 조회 허락이 결과 없이 끝나도(호출 기록 저장 실패, 호출 중 예외, 진행 중 전이 패배, 이력 조회 중 예외) 서킷이 반열림에 갇히지 않는다 (FR-005, FR-007) — 네 경우 모두 경합 없이 정해진 순서로 재현한다
- SCN-013 환불 가능 금액 초과 거절 뒤 이력 조회 직전에 서킷이 거절하면 이력을 읽지 않고 환불을 진행 중으로 두며, 환불 대사가 이력을 확인한 뒤 확정한다 (FR-005, FR-007)
- SCN-014 회원 흐름 안의 환불 이력 조회 실패도 같은 서킷이 센다 (FR-007)
- SCN-015 서킷 거절로 환불을 배치에 맡기거나 환불 이력 조회를 건너뛰면 stack trace 없는 INFO 로그가 환불·결제 식별자와 함께 남는다 (FR-006)

## 구현 지시

1. 위 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오가 적은 상태·응답·건수를 그대로 쓴다. 결제사 port는 기존 통합 테스트처럼 mock으로 두고 서킷은 실제 것을 운영 값으로 쓴다(`RequestApprovalUseCaseCircuitIntegrationTest`의 방식). 주문 취소 시나리오는 `CancelOrderUseCase`에서 시작한다. 진행 중 전이 패배(SCN-012 (다))는 경합에 맡기지 않고 DB와 손에 든 환불의 상태를 어긋나게 만들어 재현한다 — 동시성 테스트에서는 회원 흐름이 거의 늘 이겨 진 갈래가 돌지 않는다. 동시 발송(SCN-011)은 기존 동시성 테스트처럼 실제 저장소에서 회원 흐름과 발송 배치를 함께 출발시킨다 — 협력 객체를 대역으로 바꾼 테스트로는 진행 중 전이 경합이 재현되지 않는다. 서킷 상태와 서킷이 기억하는 결과 수는 Resilience4j 상태·지표에서 읽는다.
2. `ExecuteRefundUseCase`를 `architecture.md` "환불 실행의 허락 흐름"대로 바꾼다. 허락은 `READY` 확인 뒤, 진행 중 전이 전에 받는다. 출처가 `MEMBER_REQUEST`면 `PgCallGuard`에 묻고, `BATCH`면 허락을 받지 않는다. 결과 알림과 반납은 허락이 있을 때만 한다. 거절이면 INFO를 남기고 `READY`를 돌려준다. 결제사 어댑터의 결과 값을 받는 즉시 `gatewayFault`로 결과를 알리고, 메서드를 나가는 `finally`에서 반납한다.
3. `settleAgainstHistory`가 결제사 이력을 읽기 직전에 같은 방식으로 허락을 하나 더 받는다. 거절이면 INFO를 남기고 지금 이력 조회 실패와 같이 환불 상태를 확정하지 않는다. 이력 결과를 받으면 `gatewayFault`로 알리고 `finally`에서 반납한다.
4. 거절 INFO 두 줄은 `architecture.md` "로그" 표대로 식별자만 싣고 stack trace를 싣지 않는다.
5. `resend`는 `BATCH`로만 불리므로 허락을 받지 않는다. 보내기 전 이력 확인(`confirmedNotSent`)에는 서킷을 두지 않는다(`architecture.md` "환불 실행의 허락 흐름"의 이력 확인 항목).

## 주의사항

- 하지 마라: 허락을 진행 중 전이(`markInProgress`) 뒤에 받는 것. 이유: 시도 번호가 올라간 뒤라 부르지 않은 환불이 "한 번 부른 건"으로 보이고, 발송 배치가 집지 못해 환불 대사가 유예 시간 뒤에야 처리한다.
- 하지 마라: `READY`가 아닌 환불에서 허락을 받는 것. 이유: 결제사를 부르지 않는 재요청이 반열림 시험 호출 자리를 쓴다.
- 하지 마라: 허락을 받은 뒤 결과 알림이나 반납 없이 끝나는 경로를 남기는 것(이력 조회 허락 포함). 이유: 반열림 시험 호출 5건이 다 차지 않아 서버를 다시 띄울 때까지 모든 승인이 503을 받는다.
- 하지 마라: 서킷 거절을 예외로 던지거나 회원 응답을 바꾸는 것. 이유: 주문 취소는 이미 커밋됐고, 실패로 답하면 회원이 취소가 안 된 줄 알고 다시 요청한다.
- 하지 마라: 아무것도 하지 않는 `PgCallPermit` 구현을 만드는 것(익명 클래스·상수 포함). 이유: application에 두면 port와 구현이 같은 레이어에 놓여 `docs/conventions/package-structure.md` 규칙을 어긴다.
- 하지 마라: 발송 배치·환불 대사·결제 대사(`BATCH`)의 호출을 서킷에 묻거나 세는 것. 이유: 이 spec의 범위 밖이고(#418), 배치가 반열림 시험 호출 자리를 차지하면 회원 승인이 503을 받는다.
- 하지 마라: `ExecuteRefundUseCase`에 `@Transactional`을 거는 것. 이유: 결제사 호출은 트랜잭션 밖이라는 경계가 깨진다.
- 하지 마라: 시나리오·요구·완료 기준·ADR의 내부 식별자(`SCN-###`·`FR-###`·`SC-###`·`ADR-L#`)를 코드 주석·테스트 이름에 남기는 것. 이유: spec은 작업 후 아카이브되고 ADR 임시 번호는 Root Sync에서 사라져, 코드만 남았을 때 가리킬 곳이 없다. 근거가 필요하면 문장으로 적는다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest batchTest
./gradlew concurrencyTest
```
