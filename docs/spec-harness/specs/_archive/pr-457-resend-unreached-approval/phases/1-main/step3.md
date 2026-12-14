# Step 3 — reconcile-approval-resend

## 목표

대사가 다시 확인한 답이 승인 전이면, 승인 요청부터 10분까지 같은 멱등키로 승인을 다시 보내고 그 답을 반영한다.

## 관련 문서

- `docs/spec-harness/specs/resend-unreached-approval/spec.md`
- `docs/spec-harness/specs/resend-unreached-approval/scenarios.md`
- `docs/spec-harness/specs/resend-unreached-approval/architecture.md`
- `docs/spec-harness/specs/resend-unreached-approval/data-model.md`
- `docs/spec-harness/specs/resend-unreached-approval/adr.md`
- `docs/conventions/package-structure.md`
- `docs/conventions/exception.md`
- `docs/conventions/logging.md`
- `docs/conventions/testing.md`
- `src/main/java/com/commerce/payment/domain/policy/PgLookupVerdict.java`, `src/main/java/com/commerce/payment/domain/Payment.java`
- `src/main/java/com/commerce/payment/application/usecase/ReconcilePaymentUseCase.java`, `src/main/java/com/commerce/payment/application/usecase/ResolveLookupUseCase.java`, `src/main/java/com/commerce/payment/application/usecase/SendApprovalUseCase.java`
- `src/test/java/com/commerce/payment/application/usecase/ReconcilePaymentUseCaseTest.java`, `ReconcilePaymentUseCaseIntegrationTest.java`, `ResolveLookupUseCaseIntegrationTest.java`
- `src/test/java/com/commerce/payment/application/usecase/concurrency/PaymentPostProcessConcurrencyTest.java`, `src/test/java/com/commerce/payment/application/port/FakePaymentGateway.java`

## 검증 대상

- SCN-001 호출 기록을 남기지 못해 나가지 않은 승인이 완료된다 (FR-001, FR-002, FR-004, SC-001)
- SCN-002 연결에 실패한 승인이 완료된다 (FR-001, FR-004, SC-001)
- SCN-003 결제사가 오류로 답한 승인도 다시 보낸다 (FR-001)
- SCN-004 다시 보낸 승인도 호출 기록에 따로 남는다 (FR-006)
- SCN-005 다시 보낸 승인이 받아들일 수 없는 승인이다 (FR-004)
- SCN-006 승인 요청부터 10분이 되는 때에는 보낸다 (FR-002)
- SCN-007 승인 요청부터 10분이 지나면 보내지 않는다 (FR-002, SC-003)
- SCN-008 조회하는 사이 10분이 지나면 보내지 않는다 (FR-002, SC-003)
- SCN-009 승인 전이 아닌 조회 답에는 보내지 않는다 (FR-001)
- SCN-010 다른 결제 번호의 답에는 보내지 않는다 (FR-001)
- SCN-011 승인을 요청한 적 없는 시도에는 보내지 않는다 (FR-001)
- SCN-013 조회 답이 실패로 끝내면 보내지 않는다 (FR-005)
- SCN-014 다시 보낸 승인이 분명하게 거절되면 실패로 끝난다 (FR-004)
- SCN-015 다시 보낸 승인의 결과를 판단할 수 없으면 마지막 답의 값으로 남는다 (FR-004)
- SCN-016 결제사에 등록된 금액이 다른 시도가 다음 대사에서 실패로 끝난다 (FR-004, FR-005)
- SCN-017 두 대사가 같은 시도에 승인을 다시 보낸다 (FR-004, SC-002)
- SCN-018 거절 답을 반영하기 전에 시도가 완료됐다 (FR-004, SC-002)
- SCN-019 이미 승인된 결제에 승인이 한 번 더 닿는다 (FR-001, SC-002)
- SCN-020 첫 승인을 결제사가 아직 처리 중이다 (FR-004)
- SCN-021 호출 기록을 남기지 못하면 다시 보내지 않는다 (FR-006)
- SCN-022 다시 보낸 승인의 답을 받지 못한다 (FR-001, FR-004)
- SCN-023 조회 답을 받지 못하면 다시 보내지 않는다 (FR-001)
- SCN-024 한 시도의 다시 보내기가 깨져도 나머지 대사는 돈다 (FR-003)
- SCN-025 실패 반영을 커밋하지 못해도 다시 보내지 않는다 (FR-005)
- SCN-026 실패로 끝난 시도에 다시 보낸 승인이 성립한다 (FR-004, SC-002)
- SCN-027 결제 기한이 지난 뒤 다시 보낸 승인이 성립한다 (FR-004)
- SCN-028 조회하는 사이 시도가 끝나면 보내지 않는다 (FR-001)

## 구현 지시

1. 위 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오가 적은 값과 경계(정확히 10분, 10분이 지난 때, `READY`, `WAITING_FOR_DEPOSIT`, 409 `IDEMPOTENT_REQUEST_PROCESSING`)를 그대로 쓴다. 저장된 상태·주문 상태·환불·호출 기록을 확인하는 시나리오는 실제 DB 위에서 대사를 돌려 확인한다. 조회하는 사이 일어나는 일(10분이 지남, 시도가 끝남)은 결제사 가짜가 조회에 답하는 자리에서 만들고 승인 호출이 없는지 본다.
2. `domain/policy/`에 `ApprovalResendPolicy`를 만든다. 시도, 다시 확인한 답, 지금 시각을 받아 다시 보낼지 답한다. 아래를 모두 만족할 때만 보낸다.
   - 시도가 확인 중이다.
   - 답이 승인 전이고 그 결제 번호가 이 시도의 것이다.
   - 지금이 승인 요청 시각에 10분을 더한 때를 지나지 않았다. 정확히 10분이면 보낸다.
   - `PgLookupVerdict`가 그 답으로 할 일이 없다고 판정한다.
3. `ResolveLookupUseCase.resolve`가 다시 확인한 답을 돌려준다. 조회하지 못했거나 답을 옮기지 못했으면 답하지 않음을 돌려준다.
4. `ReconcilePaymentUseCase`는 다시 확인한 뒤 시도를 다시 읽고, 그때 읽은 시각으로 정책에 묻는다. 허락하면 `SendApprovalUseCase`로 시도의 주문 금액(`Payment.amount`)을 `BATCH`로 보내고 답을 반영한다. 서킷을 거치지 않고, 보낸 뒤 그 자리에서 다시 조회하지 않는다. 다시 보낸다는 사실을 INFO 로그 한 줄로 남긴다.
5. 두 흐름이 겹치는 시나리오는 `concurrency` 태그로 실제 DB 위에서 결제사 답을 붙잡아 재현한다. 결제사 가짜는 같은 멱등키의 두 번째 요청에 첫 승인과 같은 답을 준다.
6. 승인을 다시 보내지 않는다고 적은 주석(`ReconcilePaymentUseCase`, `ResolveLookupUseCase`, `Payment.approvalRequestedAt`)을 지금 동작에 맞춘다. 이미 적용된 마이그레이션 파일은 고치지 않는다.
7. spec에 적히지 않은 예외 상황을 만나면 멈추고 `status: blocked`로 끝낸다. 공통 처리로 둘 수 있어 보여도 사용자에게 물어야 한다.

## 주의사항

- 하지 마라: 조회를 보내기 전에 읽은 시각이나 조회 전에 읽은 시도로 다시 보낼지 정하는 것. 이유: 조회하는 사이 10분이 지나거나 다른 흐름이 시도를 끝낼 수 있다.
- 하지 마라: 승인 요청 시각을 다시 찍는 것. 이유: 10분을 재는 기준이 밀려 승인이 끝없이 다시 나갈 수 있다.
- 하지 마라: 새 멱등키를 만드는 것. 이유: 결제사가 새 승인으로 처리해 돈이 두 번 나갈 수 있다.
- 하지 마라: 대사 주기·간격표·유예 값을 바꾸는 것. 이유: 다른 작업의 범위다.
- 하지 마라: 시나리오·요구·완료 기준·ADR의 내부 식별자(`SCN-###`·`FR-###`·`SC-###`·`ADR-L#`)와 이슈 번호를 코드 주석·테스트 이름에 남기는 것. 이유: spec은 작업 후 보관함으로 옮겨져 코드 독자가 가리키는 곳을 찾지 못한다. 근거가 필요하면 문장으로 적는다.
- 하지 마라: `docs/`의 루트 문서(`architecture.md`, `api-spec.md`, `db-schema.md`, `conventions/`, `adr/`)를 고치는 것. 이유: Root Sync 단계에서 한 번에 맞춘다.
- 하지 마라: 환불 코드(`Refund*`, `TossCancelClassifier`, 환불 배치)를 고치는 것. 이유: 다른 작업이 같은 때 고치고 있고 이 작업의 범위가 아니다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew concurrencyTest --tests 'com.commerce.payment.*'
```
