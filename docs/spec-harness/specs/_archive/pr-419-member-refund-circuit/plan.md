# Plan: member-refund-circuit

> 이 문서는 **이 spec의 총괄 설계서**다. "무엇을·왜"(spec.md)를 받아 "어떻게 만들 것인가"를 정한다.
> 입력: `spec.md` (미확정 마커가 해소된 상태). plan은 spec을 바꾸지 않는다 — 충돌이 있으면 Clarify로 되돌아간다.
> 요구와 `불변` 시나리오는 이 plan이 확정되어 Design이 닫힐 때 동결된다.

- 상태: Draft

---

## Summary

- 회원 요청 스레드에서 바로 나가는 환불(주문 취소, 회원 승인 요청 안의 승인 반려)이 PR#410의 승인 서킷을 거치게 해, 결제사가 멈춰도 요청 스레드를 쥐지 않게 한다.
- 환불 실행(`ExecuteRefundUseCase`)이 호출 출처가 회원 요청일 때만 서킷 허락을 받는다. 결제사 어댑터는 환불 결과에 결제사 실패 여부를 싣고, 승인 반려는 부른 흐름에서 출처를 받는다.

## 기술 맥락

- **스택**: 이 저장소의 규칙 문서를 따른다.
- **새 의존성**: 없음. PR#410의 `PgCallGuard`·`PgCallPermit`과 Resilience4j 서킷 하나를 그대로 쓴다.
- **성능·제약**: 서킷 허락·결과 알림은 메모리 안의 숫자 갱신이라 환불 호출에 더해지는 비용이 없다. 서킷 값은 바꾸지 않는다.
- **규모·범위**: 부하 측정은 `spec.md` "측정 조건"을 따른다(흐름 초당 20, 조회 초당 200, 장애 중 취소 초당 20).
- **미해결 기술 선택**: 없음.

## 원칙 점검

- **위험영역 점검**: 환불 상태 전이와 이중환불 방지에 닿는다. `spec.md`에 미확정 마커가 없다. 상태와 전이는 바뀌지 않고, 기존 `READY → IN_PROGRESS` 전이가 서킷 허락 뒤에만 일어난다는 순서만 더한다(FR-002). 시도 번호가 1 이상인 건은 이력을 확인한 뒤에만 다시 보낸다는 규칙(`docs/adr/20260816-pr305-double-refund-guard-by-history-lookup.md`)을 건드리지 않는다.
- **레이어·의존 방향(`docs/conventions/package-structure.md`)**: 서킷은 application port(`PgCallGuard`)로만 본다. `ExecuteRefundUseCase`가 port에 의존하고 구현(`CircuitBreakerPgCallGuard`)은 infrastructure에 있다. `RequestApprovalUseCase`와 같은 배치다. 도메인은 바뀌지 않는다.
- **트랜잭션 경계**: `ExecuteRefundUseCase`·`CancelOrderUseCase`·`ClosePaymentUseCase`는 트랜잭션을 열지 않는다. 서킷 허락과 결제사 호출은 지금처럼 트랜잭션 밖이고, 진행 중 전이는 지금처럼 따로 커밋된다.
- **예외 처리(`docs/conventions/exception.md`)**: 결제사 어댑터는 예외를 던지지 않고 결과 값으로 돌려준다. 결제사 실패 여부도 결과 값(`PgRefundResult.gatewayFault`)에 싣는다. 서킷 거절은 예외가 아니라 빈 허락으로 받고, 환불을 배치에 맡기는 분기로 처리한다.
- **로깅(`docs/conventions/logging.md`)**: 결제사 장애는 서킷 열림 WARN이 알린다("레이어별 로그 정책" 표의 Infrastructure 칸, 서킷 상태 전환). 서킷 거절로 환불을 배치에 맡기는 분기는 장애 동안 요청마다 같은 원인으로 반복되므로 INFO로 식별자만 싣고 stack trace를 싣지 않는다(`spec.md` FR-006). PR#410 승인 흐름의 이력 조회 서킷 거절도 INFO다.
- **테스트(`docs/conventions/testing.md`)**: Application 통합 테스트는 실제 DB를 띄우고 외부 시스템 port(`PaymentGatewayPort`)만 mock으로 둔다. 서킷은 실제 구현을 쓰고 테스트마다 초기화한다(PR#410의 `RequestApprovalUseCaseCircuitIntegrationTest`와 같다).
- **ddd 검사(`adds_checks`)**: 환불 aggregate는 결제를 식별자로 참조하고 그대로다. 상태 전이는 지금처럼 `Refund`의 메서드로만 한다. 서킷 판단은 결제사라는 외부 시스템과의 연결 상태라 도메인이 아니라 흐름(usecase)에 둔다. 의존은 도메인을 향한다.

## 구조 결정

- **서킷 허락은 환불 실행 안에서 받는다.** 허락을 진행 중 전이(`markInProgress`) 전에 받아야 하는데(FR-002), 그 전이가 `ExecuteRefundUseCase.send` 안에 있다. 주문 취소와 승인 반려가 각자 허락을 받으면 같은 규칙이 두 벌이 되고 전이 순서를 지킬 수 없다.
- **출처가 서킷 적용을 가른다.** `send`·이력 조회가 이미 받는 `PgCallSource`가 `MEMBER_REQUEST`면 `PgCallGuard`에 묻고, `BATCH`면 묻지 않는다. 배치 경로는 허락을 받지 않고, 결과 알림과 반납은 허락이 있을 때만 한다. 그래서 호출 흐름은 출처와 상관없이 한 벌이고, `PgCallPermit`의 새 구현이 생기지 않는다(port와 구현을 다른 레이어에 두는 `docs/conventions/package-structure.md` 규칙).
- **승인 반려는 부른 흐름이 출처를 넘긴다(FR-008).** `RequestApprovalUseCase` → `ConfirmApprovalUseCase` → `ClosePaymentUseCase`로 `MEMBER_REQUEST`가, `ReconcilePaymentUseCase` → 같은 길로 `BATCH`가 내려간다.
- **결제사 실패 판정은 어댑터가 한다.** `PgRefundResult`에 `gatewayFault`를 더하고, 한 값만 나오는 결과(성공·`unsettled`·`terminalFailure`)는 생성 함수가 false로 고정하며, 두 값이 섞이는 결과(`unanswered`·`retryableFailure`)는 어댑터가 `gatewayFault(exchange)`로 넘긴다. PR#410의 `PgApproveResult`와 같은 규칙이다(`docs/adr/20261127-pr410-gateway-fault-decided-by-adapter.md`).
- 상세 흐름은 `architecture.md`에 있다.

## 설계 문서 구성 (이 spec에서 작성할 하위 문서)

- [x] `architecture.md` — 환불 실행의 허락 흐름, 출처 전달, 어댑터 판정, 부하 측정 구성
- [ ] `data-model.md` — 작성하지 않는다. 환불 상태·전이·식별이 바뀌지 않는다. 전이 순서는 `spec.md` 데이터 모델 절과 FR-002에 있다
- [ ] `db-schema.md` — 작성하지 않는다. 스키마 변경 없음
- [ ] `api-spec.md` — 작성하지 않는다. 응답·오류 코드가 바뀌지 않는다
- [x] `adr.md` — ADR-L1, ADR-L2
- [ ] `research.md` — 작성하지 않는다. 새 의존성 없음

## Phase 구성 *(필수)*

PR#410과 같이 둘로 나눈다. 측정은 고친 코드가 테스트로 확인된 뒤에야 의미가 있고, 측정 도구 변경은 운영 코드와 따로 검증된다.

- **`1-guard`**: 환불 실행의 서킷 허락, 어댑터의 환불 `gatewayFault`, 승인 반려의 출처 전달. 이 phase 끝에 "회원 흐름의 환불이 서킷을 거치고, 거절되면 환불이 READY·시도 번호 0으로 남으며, 배치 환불은 서킷을 거치지 않는다는 것이 테스트로 확인된다"(SCN-001~015).
- **`2-measure`**: 결제 완료 주문을 장애 중에 취소하는 부하 시나리오, 측정 뒤 환불이 다 나갈 때까지 기다리는 확인과 환불 대조, 고치기 전·뒤 측정과 결과 문서. 이 phase 끝에 "결제사가 멈추고 취소가 몰려도 30초 뒤부터 다른 API가 평소 응답이고, 측정 뒤 환불이 모두 나가 돈이 어긋나지 않는다는 측정 결과가 있다"(SCN-016~019).

## 복잡도·예외 기록

해당 없음.
