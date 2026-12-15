# Step 1 — payment-reconcile-intervals

## 목표

결제 대사를 10초마다 돌리고 결제의 간격표를 `0s,10s,30s,2m,5m,10m`으로 바꾼다. 환불은 지금 간격표를 자기 설정 키에서 읽어 집는 때가 바뀌지 않게 한다.

## 관련 문서

- `docs/spec-harness/specs/payment-reconcile-intervals/spec.md`
- `docs/spec-harness/specs/payment-reconcile-intervals/scenarios.md`
- `docs/spec-harness/specs/payment-reconcile-intervals/architecture.md`
- `docs/conventions/package-structure.md`
- `docs/conventions/exception.md`
- `docs/conventions/testing.md`
- `src/main/resources/application.yml`
- `src/main/java/com/commerce/payment/application/config/PaymentPolicyConfig.java`
- `src/main/java/com/commerce/payment/domain/policy/ReconcileSchedule.java`, `src/main/java/com/commerce/payment/domain/policy/PaymentPostProcessPolicy.java`, `src/main/java/com/commerce/payment/domain/policy/RefundPostProcessPolicy.java`
- `src/main/java/com/commerce/payment/application/usecase/ReconcilePaymentUseCase.java`
- `src/main/java/com/commerce/payment/infrastructure/persistence/JpaPaymentRepository.java`
- `src/test/java/com/commerce/payment/domain/policy/PaymentPostProcessPolicyTest.java`, `src/test/java/com/commerce/payment/domain/policy/RefundPostProcessPolicyTest.java`
- `src/test/java/com/commerce/payment/application/usecase/ReconcilePaymentUseCaseIntegrationTest.java`, `src/test/java/com/commerce/payment/application/usecase/concurrency/PaymentPostProcessConcurrencyTest.java`

## 검증 대상

- SCN-001 대사가 10초마다 돈다 (FR-001, SC-001)
- SCN-002 방금 결과를 모르게 된 결제를 바로 집는다 (FR-002, FR-003, SC-001)
- SCN-003 결과가 나오지 않는 결제가 간격표대로 다시 집힌다 (FR-002, FR-004, SC-002)
- SCN-004 집은 횟수마다 간격이 지나야 다시 집는다 (FR-002, FR-004)
- SCN-005 승인 요청부터 30초가 지나야 답을 기다리는 결제를 집는다 (FR-003)
- SCN-006 간격표를 다 쓴 결제도 계속 집는다 (FR-002)
- SCN-007 환불을 집는 때가 그대로다 (FR-006)
- SCN-008 결제의 간격표를 바꿔도 환불의 간격이 바뀌지 않는다 (FR-007)
- SCN-011 두 서버가 같은 주기에 같은 결제를 고른다 (FR-002, SC-003)
- SCN-012 한 서버가 승인을 다시 보내는 사이 다른 서버가 같은 결제를 집는다 (FR-004)
- SCN-016 뒤에 보낸 승인이 앞 승인을 처리 중이라는 답을 받는다 (FR-004)
- SCN-013 결제사가 답하지 않으면 집은 기록만 남는다 (FR-002)
- SCN-014 대상 조회가 인덱스를 탄다 (SC-004) — `research.md`에 잰 결과가 있다. 이 step은 대상 조회문과 인덱스를 바꾸지 않는 것으로 그 결과를 지키고, 리뷰에서 diff로 조회문과 마이그레이션이 그대로인지 본다
- SCN-015 한 회차가 대상을 고르는 사이 다른 서버가 집는다 (FR-004, SC-003)

## 구현 지시

1. 위 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오가 적은 값과 경계를 그대로 쓴다. 시나리오의 상황과 기대 결과를 이미 모두 확인하는 테스트가 있으면 새로 만들지 않고 그대로 쓴다.
2. `application.yml`에서 `payment.postprocess.reconcile.cron`을 `*/10 * * * * *`로, `payment.postprocess.reconcile.intervals`를 `0s,10s,30s,2m,5m,10m`으로 바꾸고, `payment.postprocess.refund.reconcile.intervals`를 `10s,30s,2m,5m,10m`으로 더한다. 설정 주석에는 다음을 짧게 남긴다. 간격표의 값은 실측이 아니라 추정값이다. 결제의 첫 값 0초는 첫 확인을 간격 없이 한다는 뜻이고 바꿔도 첫 확인이 늦어지지 않는다. 둘째 값부터는 다른 서버가 같은 주기에 또 집는 것을 막으므로 0초 가까이 줄이지 않는다. 환불의 첫 값은 마지막으로 보낸 때부터 첫 확인까지 실제로 기다리는 시간이다.
3. `PaymentPolicyConfig`의 환불 정책이 새 키를 읽게 한다. 밀림 기준과 통지 간격은 지금처럼 결제와 같은 키를 읽는다.
4. 간격과 주기의 값을 확인하는 테스트는 테스트 안에 값을 다시 적은 정책이 아니라 실제 `application.yml`에서 만든 정책과 cron으로 확인한다.
5. 다시 집히는 주기는 실제 DB에서 시계를 10초씩 옮기며 대사를 돌려 확인한다. 집히지 않아야 하는 주기에 집히지 않은 것까지 본다.
6. 두 대사가 겹치는 경우는 실제 DB의 동시성 테스트로 확인한다.
   - 같은 주기에 같은 결제를 고른 경우: 두 대사가 모두 대상을 고른 뒤에 집게 하고, 집은 횟수가 1인 것과 결제사 조회가 한 번인 것을 함께 본다.
   - 승인을 다시 보내다 겹친 경우: 기존 테스트에서 뒤 대사가 집는 때를 앞 대사가 집은 지 10초보다 조금이라도 더 지난 때로 고친다. 정확히 10초에는 대상이 아니다.
   - 뒤 대사가 처리 중이라는 답을 받은 경우: 시도는 `IN_PROGRESS`에서 시작한다. `UNKNOWN`에서 시작하면 처리 중 답이 바꾸는 값이 없어 부딪히지 않는다. 그 답이 먼저 저장된 뒤 앞 대사가 결제를 읽는 순서와, 앞 대사가 결제를 읽고 저장하기 직전에 그 답이 저장돼 부딪히는 순서를 모두 만들고 어느 쪽이든 완료가 하나인 것을 본다. 앞 대사를 이어 가기 전에 시도가 `UNKNOWN`인 것도 확인한다. `FakePaymentGateway`는 이미 승인한 결제에는 정해 둔 답 대신 첫 승인 답을 돌려주므로, 확인하지 않으면 처리 중 답 없이도 통과한다.
7. 사실과 달라진 주석과 테스트 이름을 고친다. 결제와 환불이 같은 간격표를 쓴다는 것, 1분 주기를 전제한 것, `JpaPaymentRepository`에서 간격표의 첫 값을 줄이면 방어가 사라진다는 것이 해당한다. 마지막 주석은 다른 서버가 같은 주기에 또 집는 것을 막는 쪽이 첫 값이 아니라 둘째 값부터의 간격이라고 고친다. 이 간격이 지나 있으면 횟수의 재확인과 낙관 락은 그 중복을 막지 못한다.
8. spec에 적히지 않은 예외 상황을 만나면 멈추고 `status: blocked`로 끝낸다. 공통 처리로 둘 수 있어 보여도 사용자에게 물어야 한다. 사용자가 공통 처리로 두기로 한 것은 `docs/spec-harness/specs/payment-reconcile-intervals/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 집은 횟수로 간격을 고르는 계산이나 대상 조회문을 바꾸는 것. 이유: 지금 계산이 이미 집은 횟수를 인덱스로 쓰고, 조회문이 바뀌면 잰 실행 계획을 쓸 수 없다.
- 하지 마라: 환불의 간격, 환불 배치의 주기, 유예 30초를 바꾸는 것. 이유: 환불의 첫 확인이 빨라지면 오류로 답한 취소가 늦게 드러날 때 두 번 취소될 위험이 커지고, 유예가 짧아지면 회원 요청의 승인과 겹친다.
- 하지 마라: 한 회차에 집는 개수를 제한하거나 여러 건을 동시에 조회하게 하는 것. 이유: 이 작업의 범위가 아니다.
- 하지 마라: 시나리오·요구·완료 기준·ADR의 내부 식별자(`SCN-###`·`FR-###`·`SC-###`·`ADR-L#`)와 이슈 번호를 코드 주석·테스트 이름에 남기는 것. 이유: spec은 작업 후 보관함으로 옮겨져 코드 독자가 가리키는 곳을 찾지 못한다. 근거가 필요하면 문장으로 적는다.
- 하지 마라: `docs/`의 루트 문서(`architecture.md`, `api-spec.md`, `db-schema.md`, `conventions/`, `adr/`)를 고치는 것. 이유: Root Sync 단계에서 한 번에 맞춘다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest --tests 'com.commerce.payment.*'
./gradlew concurrencyTest --tests 'com.commerce.payment.*'
```
