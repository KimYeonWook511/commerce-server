# Step 3 — approval-flow-circuit

## 목표

회원 승인 흐름(`RequestApprovalUseCase`)이 결제 상태 확인 뒤, 진행 중 전이 전에 서킷 허락을 받는다. 거절이면 결제를 `READY`로 둔 채 503(`PAYMENT_PG_UNAVAILABLE`)으로 답한다. 같은 흐름의 이력 조회도 같은 서킷 허락을 받는다.

## 관련 문서

- `docs/spec-harness/specs/payment-approval-isolation/spec.md` — FR-003~FR-006, FR-010, 가정(오류 코드·문구)
- `docs/spec-harness/specs/payment-approval-isolation/scenarios.md`
- `docs/spec-harness/specs/payment-approval-isolation/architecture.md` — "승인 흐름의 순서", 배치
- `docs/spec-harness/specs/payment-approval-isolation/plan.md` — "구조 결정" 4, "테스트 사이 서킷 상태 격리"
- `docs/spec-harness/specs/payment-approval-isolation/api-spec.md`
- `docs/conventions/exception.md`, `docs/adr/20260711-pr282-domain-exception-error-category.md` — 오류 코드와 분류
- `docs/conventions/package-structure.md` — `@Transactional` 위치
- `docs/conventions/testing.md` — 통합·동시성 테스트 작성 방식, "Mock 사용 원칙"
- step 1의 `PgCallGuard`·`PgCallPermit`·`CircuitBreakerPgCallGuard`, step 2의 `gatewayFault`
- `src/main/java/com/commerce/payment/application/usecase/RequestApprovalUseCase.java`
- `src/test/java/com/commerce/payment/application/usecase/RequestApprovalUseCaseIntegrationTest.java`, `src/test/java/com/commerce/payment/application/usecase/concurrency/`

## 검증 대상

- SCN-001 서킷이 열려 있으면 승인을 결제사에 보내지 않고 503으로 답하며 결제는 READY로 남는다 (FR-001, FR-003, FR-004, SC-005)
- SCN-002 503으로 거절된 결제는 서킷이 닫힌 뒤 같은 승인으로 성공한다 (FR-003, FR-004)
- SCN-003 이미 성공·진행 중·결과 불명·종결된 결제의 승인은 서킷이 열려 있어도 지금과 같은 응답을 받는다 (FR-003) — `SUCCEEDED`·`IN_PROGRESS`·`UNKNOWN`·`FAILED`·주문 만료로 종결된 결제 다섯 경우
- SCN-010 시험 호출 허락이 결제사를 부르지 못하거나 예외로 끝나도 서킷이 반열림에 갇히지 않는다 (FR-010) — 진행 중 전이에서 지는 경우, 호출 기록 저장이 실패하는 경우, 결제사 승인 호출이 예외로 끝나는 경우, 이력 조회가 예외로 끝나는 경우
- SCN-011 결제사가 제대로 답하지 못한 결과는 실패로 센다 (FR-002) — 승인 흐름이 결과의 `gatewayFault`를 그대로 서킷에 넘겨 10번째 결과 뒤 열리는지
- SCN-012 결제사 승인 거절과 우리 설정 문제는 실패로 세지 않는다 (FR-002) — 그 결과들로는 열리지 않고, 각 결제가 지금 규칙대로 처리되는지
- SCN-013 읽기 제한 시간 안에 온 느린 성공은 실패로 세지 않는다 (FR-002) — 성공 20건 뒤에도 서킷이 닫혀 있는지
- SCN-014 같은 결제에 승인이 동시에 둘 오면 결제사는 한 번만 불리고 진 쪽은 서킷 판정에 들어가지 않는다 (FR-010)
- SCN-015 승인 뒤 이력 조회 직전에 서킷 허락을 받지 못하면 이력을 읽지 않고 결과 불명으로 둔다 (FR-005, FR-006) — 서킷이 열린 경우와 반열림에서 시험 호출 자리가 다 찬 경우
- SCN-016 이력 조회의 실패도 같은 서킷이 센다 (FR-005)

## 구현 지시

1. 위 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오가 적은 상태·응답 코드·건수를 그대로 쓴다. 결제사 port는 기존 통합 테스트처럼 mock으로 두고 서킷은 실제 것을 쓴다. 동시 승인(SCN-014)은 기존 동시성 테스트처럼 실제 저장소에서 두 요청을 함께 출발시킨다 — 협력 객체를 대역으로 바꾼 테스트로는 진행 중 전이 경합이 재현되지 않는다. 서킷이 기억하는 결과 수는 Resilience4j 지표에서 읽는다.
2. `PaymentErrorCode`에 `PAYMENT_PG_UNAVAILABLE`(분류 `UNAVAILABLE`, 코드 값 `PAYMENT-503-1`, 문구 "결제사와의 연결이 원활하지 않습니다. 잠시 후 다시 시도해 주세요")을 더한다.
3. `RequestApprovalUseCase`를 `architecture.md` "승인 흐름의 순서"대로 바꾼다. 서킷 허락은 상태 확인에서 `READY`일 때만, 진행 중 전이 전에 받는다. 진행 중 전이·호출 기록 저장에서 끝나면 `release()` 후 지금처럼 처리한다. 결제사 호출이 끝나면 결과의 `gatewayFault`로 `complete`한다. 이력 조회 직전에 다시 허락을 받고, 비었으면 지금의 결과 불명 처리로 간다. 받은 허락(승인용·이력 조회용)은 `finally`에서 끝내, 결과를 알리지 않은 채 흐름이 끝나면(예외·`Error` 포함) `release()`한다.
4. `docs/conventions/testing.md` "Mock 사용 원칙"의 Application 통합 테스트 줄을 "DB·Redis 같은 우리 쪽 인프라는 Testcontainers로 실제로 띄운다. 테스트에서 부를 수 없는 외부 시스템(결제사, 알림 등)의 port는 mock한다. 실제 인프라로는 일으키기 어려운 실패(저장 실패 등)를 만들 때는 실제 빈을 spy로 감싸 실패를 주입할 수 있다"는 뜻으로 고친다. 같은 문서의 다른 절과 어긋나는 문장이 없는지 함께 보고, 고친 뒤 저장소의 `doc-review` skill 기준(처음 읽는 사람이 바로 이해하는가)으로 다시 읽는다.
5. `application-test.yml`에서 `sliding-window-size`·`minimum-number-of-calls`를 크게 두어, 결제사 실패를 mock으로 돌려주는 기존 테스트들이 공유 컨텍스트의 서킷을 열지 못하게 한다. 서킷을 확인하는 테스트는 30초를 기다리지 않고 Resilience4j의 상태 전환 메서드(`transitionToOpenState`·`transitionToHalfOpenState` 등)로 서킷 상태를 직접 만들고 테스트마다 초기화(`reset`)한다. 열림 시간 하한 검사를 피하려고 설정을 우회하지 않는다.

## 주의사항

- 하지 마라: 서킷 허락을 상태 확인보다 먼저 받는 것. 이유: 서킷이 열려 있으면 이미 성공한 결제의 중복 승인이 200 대신 503을 받는다.
- 하지 마라: 서킷 허락을 진행 중 전이 뒤에 받는 것. 이유: 거절된 결제가 `IN_PROGRESS`에 남아 회원이 다시 승인할 수 없고 대사에 넘어간다.
- 하지 마라: 허락을 받은 뒤 `complete`나 `release` 없이 끝나는 경로를 남기는 것(이력 조회 허락 포함). 이유: 반열림 시험 호출 5건이 영원히 다 차지 않아 서버를 다시 띄울 때까지 모든 승인이 503을 받는다.
- 하지 마라: 이력 조회 전 서킷 거절을 503으로 답하는 것. 이유: 승인 호출은 이미 결제사에 갔으므로 결과를 모르는 상태이고, 지금 계약은 결과 불명 처리다.
- 하지 마라: 서킷 허락을 트랜잭션 안에서 받거나 `RequestApprovalUseCase`에 `@Transactional`을 거는 것. 이유: 결제사 호출은 트랜잭션 밖이라는 경계가 깨진다.
- 하지 마라: 시나리오 식별자를 테스트 이름·주석에 남기는 것. 이유: spec은 작업 후 아카이브되고 코드만 남는다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest batchTest
./gradlew concurrencyTest
```
