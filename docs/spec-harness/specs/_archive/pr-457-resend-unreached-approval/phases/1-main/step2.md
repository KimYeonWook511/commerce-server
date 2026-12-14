# Step 2 — shared-approval-send

## 목표

승인을 부르고 답을 반영하는 일을 회원 승인 요청과 대사가 함께 쓸 `SendApprovalUseCase`로 옮기고, 승인 답이 확인 중 두 상태(`IN_PROGRESS`·`UNKNOWN`)에 똑같이 반영되게 한다. 회원 승인 요청의 동작은 그대로다.

## 관련 문서

- `docs/spec-harness/specs/resend-unreached-approval/spec.md`
- `docs/spec-harness/specs/resend-unreached-approval/scenarios.md`
- `docs/spec-harness/specs/resend-unreached-approval/architecture.md`
- `docs/spec-harness/specs/resend-unreached-approval/data-model.md`
- `docs/conventions/package-structure.md`
- `docs/conventions/exception.md`
- `docs/conventions/optimistic-lock.md`
- `docs/conventions/testing.md`
- `src/main/java/com/commerce/payment/domain/Payment.java`
- `src/main/java/com/commerce/payment/application/service/PaymentService.java`, `src/main/java/com/commerce/payment/application/service/PgCallLogService.java`
- `src/main/java/com/commerce/payment/application/usecase/ApprovePaymentUseCase.java`, `src/main/java/com/commerce/payment/application/usecase/ResolveLookupUseCase.java`
- `src/test/java/com/commerce/payment/domain/PaymentTest.java`, `src/test/java/com/commerce/payment/application/usecase/ApprovePaymentUseCaseIntegrationTest.java`, `src/test/java/com/commerce/payment/application/usecase/concurrency/ApprovePaymentUseCaseConcurrencyTest.java`

## 검증 대상

- SCN-012 회원의 승인 요청 안에서는 다시 보내지 않는다 (FR-003)
- SCN-014 다시 보낸 승인이 분명하게 거절되면 실패로 끝난다 (FR-004) — 여기서는 두 상태의 전이를 확인한다
- SCN-015 다시 보낸 승인의 결과를 판단할 수 없으면 마지막 답의 값으로 남는다 (FR-004) — 여기서는 두 상태의 전이를 확인한다
- SCN-018 거절 답을 반영하기 전에 시도가 완료됐다 (FR-004, SC-002) — 실제 DB에서 두 순서(완료가 먼저 커밋된 시도에 반영, 반영하다 커밋 전에 완료와 부딪힘)를 모두 만든다
- SCN-026 실패로 끝난 시도에 다시 보낸 승인이 성립한다 (FR-004, SC-002) — 실제 DB에서 `FAILED`인 시도에 승인 답을 반영한다

## 구현 지시

1. 위 시나리오를 테스트로 옮기는 것부터 시작한다. 완료와 부딪히는 두 순서는 `docs/conventions/testing.md`의 결정론적 제어 패턴으로 만들고 `concurrency` 태그를 단다. 판단할 수 없는 답의 반영이 완료와 부딪히는 경우도 같은 두 순서로 확인한다.
2. `Payment.decline`과 `Payment.markUnknown`이 확인 중 두 상태를 모두 받게 한다. 끝난 시도와 `READY`는 지금처럼 바꾸지 않고 false를 돌려준다. `markUnknown`은 `UNKNOWN`에서도 이유 없는 거절 여부와 거절 사유를 넘겨받은 값으로 저장하며, 값이 비어 있어도 그대로 저장한다.
3. `application/usecase/`에 `SendApprovalUseCase`를 만들어 `ApprovePaymentUseCase`의 호출 기록 시작, 결제사 호출, 답 반영, 호출 결과 기록을 옮긴다. 트랜잭션을 열지 않는다. 결제사를 부르는 일과 답을 반영하는 일을 나눠 부를 수 있어야 한다. 회원 요청은 부른 직후, 답을 반영하기 전에 서킷에 결과를 알리기 때문이다.
4. 서킷 허락을 받고 알리고 돌려주는 일과, 판단할 수 없는 답을 받았을 때 그 자리에서 한 번 조회하는 일은 `ApprovePaymentUseCase`에 남긴다. 호출 기록을 남기지 못하면 부르지 않고 허락을 돌려준다.
5. 호출 기록 저장 실패, 답 반영 실패, 호출 결과 기록 실패는 지금과 같이 로그를 남기고 확인 중으로 둔다.
6. 바뀐 전이에 맞지 않게 된 주석과 테스트를 고친다.
7. spec에 적히지 않은 예외 상황을 만나면 멈추고 `status: blocked`로 끝낸다. 공통 처리로 둘 수 있어 보여도 사용자에게 물어야 한다.

## 주의사항

- 하지 마라: 회원 승인 요청이 서킷에 알리는 시점과 그 자리의 조회 순서를 바꾸는 것. 이유: 조회가 서킷의 허락을 다시 받으므로 승인 호출의 결과를 먼저 알려야 한다.
- 하지 마라: 전에 저장한 거절 사유를 남기려고 값을 비교하는 것. 이유: 마지막 답의 값으로 저장하기로 정했다.
- 하지 마라: 확인 중이 아닌 시도라고 승인 답을 버리는 것. 이유: 돈이 빠졌는데 완료도 환불도 남지 않는다.
- 하지 마라: 대사에서 승인을 보내는 것. 이유: 뒤 step이 조건과 함께 만든다.
- 하지 마라: 시나리오·요구·완료 기준·ADR의 내부 식별자(`SCN-###`·`FR-###`·`SC-###`·`ADR-L#`)와 이슈 번호를 코드 주석·테스트 이름에 남기는 것. 이유: spec은 작업 후 보관함으로 옮겨져 코드 독자가 가리키는 곳을 찾지 못한다. 근거가 필요하면 문장으로 적는다.
- 하지 마라: `docs/`의 루트 문서(`architecture.md`, `api-spec.md`, `db-schema.md`, `conventions/`, `adr/`)를 고치는 것. 이유: Root Sync 단계에서 한 번에 맞춘다.
- 하지 마라: 환불 코드(`Refund*`, `TossCancelClassifier`, 환불 배치)를 고치는 것. 이유: 다른 작업이 같은 때 고치고 있고 이 작업의 범위가 아니다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest --tests 'com.commerce.payment.*'
./gradlew concurrencyTest --tests 'com.commerce.payment.*'
```
