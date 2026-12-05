# Step 3 — member-flow-alert-failure

## 목표

알림 전송이 실패해도 회원 결제 응답과 결제 상태가 바뀌지 않는다는 것을 테스트로 확인한다. 통지 배치와 대사 밀림 알림이 실패한 건을 다음 주기에 다시 보낸다는 기존 테스트가 그대로 통과하는지 확인한다.

## 관련 문서

- `docs/spec-harness/specs/ops-alert-slack/spec.md` — FR-002, FR-003
- `docs/spec-harness/specs/ops-alert-slack/scenarios.md` — SCN-006~009
- `docs/spec-harness/specs/ops-alert-slack/plan.md` — "시나리오 충족 점검"
- `docs/conventions/testing.md`
- `src/main/java/com/commerce/payment/application/usecase/ResolveLookupUseCase.java` — `notifyAfterCommit`, `confirmOtherAndFail`
- `src/main/java/com/commerce/payment/application/usecase/ApprovePaymentUseCase.java` — `reflect`
- `src/test/java/com/commerce/payment/application/usecase/ApprovePaymentUseCaseIntegrationTest.java` — "승인 답에 다른 결제 번호가 실려 오면 이 시도는 실패이고 …" 테스트가 같은 상황을 만든다
- `src/test/java/com/commerce/payment/application/usecase/NotifyPaymentUseCaseIntegrationTest.java`, `NotifyRefundUseCaseIntegrationTest.java`, `ReconcilePaymentUseCaseTest.java` — 전송 실패 테스트가 이미 있다

## 검증 대상

- SCN-006 결제 통지에서 전송이 실패한 건은 통지 시각이 남지 않고 다음 주기에 다시 알린다 (FR-002, SC-001) — 기존 테스트
- SCN-007 환불 통지에서 전송이 실패한 건은 통지 시각이 남지 않고 다음 주기에 다시 알린다 (FR-002, SC-001) — 기존 테스트
- SCN-008 대사 밀림 알림이 실패하면 다음 주기에 다시 알린다 (FR-002) — 기존 테스트
- SCN-009 회원 결제 요청 안의 알림 전송이 실패해도 회원 응답과 결제 상태는 성공했을 때와 같다 (FR-003, SC-002)

## 구현 지시

1. SCN-009를 테스트로 옮기는 것부터 시작한다. `ApprovePaymentUseCaseIntegrationTest`에서 승인 답이 다른 시도의 결제 번호를 가리키는 상황을 만들고, `NotificationPort`의 수동 검토 알림이 `RuntimeException`을 던지게 한다. 회원 응답과 두 시도의 결제 상태가 알림이 성공하는 기존 테스트의 기대와 같은지 확인한다.
2. SCN-006~008은 기존 테스트가 확인한다. 새로 쓰지 않고 그대로 통과하는지만 본다.
3. 운영 코드는 고치지 않는다. 테스트가 실패하면 운영 코드를 고치지 말고 멈추고 `status: blocked`로 끝낸다.
4. spec에 적히지 않은 예외 상황을 만나면 `docs/conventions/exception.md` "공통 처리를 먼저 고른다"를 따른다. 이 spec은 "적지 않은 예외는 공통 처리를 따르고 나중에 확인받는다"를 승인받지 않았으므로, 그런 상황이면 멈추고 `status: blocked`로 끝낸다. 공통 처리로 둔 것이 생기면 `docs/spec-harness/specs/ops-alert-slack/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: `ApprovePaymentUseCase`·`ResolveLookupUseCase` 등 결제 흐름 코드를 고치는 것. 이유: 회원 흐름의 알림 실패는 이미 커밋 뒤에 감싸 부르고, 다른 작업이 같은 파일을 고치고 있어 머지 때 겹친다.
- 하지 마라: 기존 테스트의 단언을 바꾸거나 지우는 것. 이유: 이 step은 기존 동작이 그대로인지 확인하는 것이다.
- 하지 마라: 시나리오·요구·완료 기준·ADR의 내부 식별자(`SCN-###`·`FR-###`·`SC-###`·`ADR-L#`)를 코드 주석·테스트 이름에 남기는 것. 이유: spec은 작업 후 아카이브되어 코드만 남았을 때 가리킬 곳이 없다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
```
