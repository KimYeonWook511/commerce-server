# Step 1 — toss-approval-answer-split

## 목표

토스의 조회 답 `IN_PROGRESS`를 승인 전으로 갈라 도메인까지 전하고, 승인 답 409 `IDEMPOTENT_REQUEST_PROCESSING`의 문구를 거절 사유로 쓰지 않으며, 승인 호출의 읽기 제한 시간을 부르는 자리로 고르게 한다. 결제 흐름의 동작은 아직 바뀌지 않는다.

## 관련 문서

- `docs/spec-harness/specs/resend-unreached-approval/spec.md`
- `docs/spec-harness/specs/resend-unreached-approval/scenarios.md`
- `docs/spec-harness/specs/resend-unreached-approval/architecture.md`
- `docs/spec-harness/specs/resend-unreached-approval/data-model.md`
- `docs/conventions/package-structure.md`
- `docs/conventions/testing.md`
- `src/main/java/com/commerce/payment/domain/PgLookupOutcome.java`, `src/main/java/com/commerce/payment/domain/PgLookupAnswer.java`, `src/main/java/com/commerce/payment/domain/policy/PgLookupVerdict.java`
- `src/main/java/com/commerce/payment/application/port/PaymentGatewayPort.java`, `src/main/java/com/commerce/payment/application/port/dto/PgLookupResult.java`, `src/main/java/com/commerce/payment/application/port/dto/PgCallSource.java`
- `src/main/java/com/commerce/payment/application/usecase/ResolveLookupUseCase.java`, `src/main/java/com/commerce/payment/application/usecase/ApprovePaymentUseCase.java`
- `src/main/java/com/commerce/payment/infrastructure/pg/toss/TossResponseClassifier.java`, `TossClient.java`, `TossPaymentGatewayAdapter.java`, `TossProperties.java`
- `src/test/java/com/commerce/payment/infrastructure/pg/toss/TossPaymentGatewayAdapterTest.java`, `src/test/java/com/commerce/payment/domain/policy/PgLookupVerdictTest.java`, `src/test/java/com/commerce/payment/application/port/FakePaymentGateway.java`

## 검증 대상

- SCN-009 승인 전이 아닌 조회 답에는 보내지 않는다 (FR-001) — 여기서는 토스의 `IN_PROGRESS`만 승인 전이고 `READY`·`WAITING_FOR_DEPOSIT`은 끝나지 않음으로 남는 것까지 확인한다
- SCN-020 첫 승인을 결제사가 아직 처리 중이다 (FR-004) — 여기서는 409 답이 판단할 수 없음이고 문구가 거절 사유로 나오지 않는 것까지 확인한다
- 대사 승인의 읽기 제한 시간은 5초, 회원 요청은 10초다 (`spec.md` 제약사항)
- 기존 동작 유지: 승인 전 답도 다시 확인의 판정(`PgLookupVerdict`)에서는 지금의 끝나지 않은 답과 같은 결과를 낸다

## 구현 지시

1. 위 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오가 적은 값(`IN_PROGRESS`, `READY`, `WAITING_FOR_DEPOSIT`, 409 `IDEMPOTENT_REQUEST_PROCESSING`)을 그대로 쓴다.
2. `PgLookupOutcome`과 `PgLookupResult.Status`에 승인 전 `AWAITING_APPROVAL`을 더하고 `PgLookupAnswer`에 그 정적 팩토리를 더한다. 결제 번호는 끝나지 않은 답처럼 반드시 있어야 한다. `ResolveLookupUseCase`의 변환도 맞춘다.
3. `TossResponseClassifier`의 조회 분류에서 `IN_PROGRESS`만 승인 전으로 보낸다.
4. `PgLookupVerdict`는 승인 전 답을 끝나지 않은 답과 같게 판정한다.
5. 승인 분류에서 409 `IDEMPOTENT_REQUEST_PROCESSING`을 판단할 수 없음으로 두고 문구를 담지 않는다.
6. `PaymentGatewayPort.approve`가 `PgCallSource`를 받게 하고, `TossClient`가 조회와 같은 방식으로 제한 시간을 고른다. 회원 요청은 읽기 10초, 대사는 5초다. `ApprovePaymentUseCase`는 `MEMBER_REQUEST`를 넘긴다. 부르는 자리마다 제한 시간이 다르게 걸리는 것을 테스트로 확인한다.
7. 바뀐 시그니처와 갈래에 맞지 않게 된 기존 테스트와 주석을 고친다.
8. spec에 적히지 않은 예외 상황을 만나면 멈추고 `status: blocked`로 끝낸다. 공통 처리로 둘 수 있어 보여도 사용자에게 물어야 한다.

## 주의사항

- 하지 마라: 승인 전 답에서 승인을 다시 보내는 것. 이유: 뒤 step이 조건과 함께 만든다.
- 하지 마라: 새 읽기 제한 시간 설정을 만드는 것. 이유: 대사 조회의 읽기 제한 시간을 함께 쓰기로 정했다.
- 하지 마라: `sandbox` 태그 테스트를 돌리는 것. 이유: 실제 토스를 부르는 일은 구현이 끝난 뒤 사용자에게 확인받고 한다. 컴파일만 되게 맞춘다.
- 하지 마라: 시나리오·요구·완료 기준·ADR의 내부 식별자(`SCN-###`·`FR-###`·`SC-###`·`ADR-L#`)와 이슈 번호를 코드 주석·테스트 이름에 남기는 것. 이유: spec은 작업 후 보관함으로 옮겨져 코드 독자가 가리키는 곳을 찾지 못한다. 근거가 필요하면 문장으로 적는다.
- 하지 마라: `docs/`의 루트 문서(`architecture.md`, `api-spec.md`, `db-schema.md`, `conventions/`, `adr/`)를 고치는 것. 이유: Root Sync 단계에서 한 번에 맞춘다.
- 하지 마라: 환불 코드(`Refund*`, `TossCancelClassifier`, 환불 배치)를 고치는 것. 이유: 다른 작업이 같은 때 고치고 있고 이 작업의 범위가 아니다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest --tests 'com.commerce.payment.*'
```
