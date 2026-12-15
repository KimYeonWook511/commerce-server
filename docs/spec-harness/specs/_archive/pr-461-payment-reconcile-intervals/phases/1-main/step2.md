# Step 2 — reconcile-round-no-overlap-test

## 목표

결제 대사의 한 회차가 주기보다 길어져도 다음 회차가 겹치지 않고, 끝난 뒤 밀린 주기를 몰아서 돌지 않는 것을 테스트로 고정한다. 운영 코드는 바꾸지 않는다.

## 관련 문서

- `docs/spec-harness/specs/payment-reconcile-intervals/spec.md`
- `docs/spec-harness/specs/payment-reconcile-intervals/scenarios.md`
- `docs/spec-harness/specs/payment-reconcile-intervals/architecture.md`
- `docs/conventions/exception.md`
- `docs/conventions/testing.md`
- `src/main/java/com/commerce/payment/presentation/scheduler/PaymentPostProcessScheduler.java`, `src/main/java/com/commerce/payment/presentation/scheduler/PaymentSchedulerConfig.java`
- `src/test/java/com/commerce/payment/presentation/scheduler/RefundBatchSchedulingConcurrencyTest.java`
- `src/test/java/com/commerce/payment/infrastructure/pg/PgCircuitBreakerConfigTest.java`

## 검증 대상

- SCN-009 앞 회차가 끝나지 않으면 다음 회차가 시작하지 않는다 (FR-005)
- SCN-010 길어진 회차가 끝나면 다음 주기에 다시 돈다 (FR-005)

## 구현 지시

1. 위 시나리오를 테스트로 옮기는 것부터 시작한다.
2. 실제 진입점(`PaymentPostProcessScheduler`)과 실제 풀 구성(`PaymentSchedulerConfig`)을 띄우고, 주기만 테스트 설정으로 1초로 줄인다. 대사가 부르는 유스케이스는 대역으로 바꿔 한 회차를 붙잡는다. DB와 결제사는 필요하지 않다.
3. 한 회차를 붙잡은 채 주기가 두 번 넘게 지나는 동안 시작된 회차가 하나뿐인 것을 본다.
4. 붙잡은 회차를 놓은 뒤, 건너뛴 주기만큼 몰아서 시작하지 않는 것을 본다. 놓은 뒤 시작한 회차가 둘 이상 쌓일 때까지 기다려 시작 시각이 모두 서로 다른 초에 있는지 확인한다.
5. 테스트가 끝나면 컨텍스트를 닫아 주기 실행이 다른 테스트에 남지 않게 한다. 테스트에는 `concurrency` 태그를 단다.
6. spec에 적히지 않은 예외 상황을 만나면 멈추고 `status: blocked`로 끝낸다. 공통 처리로 둘 수 있어 보여도 사용자에게 물어야 한다. 사용자가 공통 처리로 두기로 한 것은 `docs/spec-harness/specs/payment-reconcile-intervals/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: `Thread.sleep`으로 시간을 맞추거나 시작 시각을 밀리초까지 단언하는 것. 이유: 실행 환경이 느리면 실패가 들쭉날쭉해진다. 조건은 Awaitility로 기다린다.
- 하지 마라: 테스트를 위해 운영 코드에 잠금이나 실행 중 표시를 더하는 것. 이유: 겹치지 않는 것은 cron 주기 실행이 이미 지킨다.
- 하지 마라: 시나리오·요구·완료 기준·ADR의 내부 식별자(`SCN-###`·`FR-###`·`SC-###`·`ADR-L#`)와 이슈 번호를 코드 주석·테스트 이름에 남기는 것. 이유: spec은 작업 후 보관함으로 옮겨져 코드 독자가 가리키는 곳을 찾지 못한다. 근거가 필요하면 문장으로 적는다.
- 하지 마라: `docs/`의 루트 문서를 고치는 것. 이유: Root Sync 단계에서 한 번에 맞춘다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew concurrencyTest --tests 'com.commerce.payment.presentation.scheduler.*'
```
