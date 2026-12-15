# Step 3 — payment-intervals-past-ten-minutes

## 목표

결제의 간격표를 `0s,10s,30s,2m,5m,10m`에서 `0s,10s,30s,2m,3m,5m,10m`으로 바꾼다. 승인 요청부터 10분이 지난 직후에도 한 번 확인해, "그런 결제 없음"으로 답하는 결제를 그때 실패로 끝내고, 결제사가 인증 뒤 10분쯤 만료시킨다고 보는(추정) 결제도 그때 만료 답을 받게 한다. step 1이 만든 설정과 테스트를 새 값에 맞춘다.

## 관련 문서

- `docs/spec-harness/specs/payment-reconcile-intervals/spec.md`
- `docs/spec-harness/specs/payment-reconcile-intervals/scenarios.md`
- `docs/spec-harness/specs/payment-reconcile-intervals/adr.md`
- `docs/conventions/exception.md`
- `docs/conventions/testing.md`
- `src/main/resources/application.yml`
- `src/main/java/com/commerce/payment/domain/policy/PgLookupVerdict.java`
- `src/test/java/com/commerce/payment/application/config/PaymentPolicyConfigTest.java`
- `src/test/java/com/commerce/payment/application/usecase/ReconcilePaymentUseCaseIntegrationTest.java`

## 검증 대상

- SCN-003 결과가 나오지 않는 결제가 간격표대로 다시 집힌다 (FR-002, FR-004, SC-002)
- SCN-004 집은 횟수마다 간격이 지나야 다시 집는다 (FR-002, FR-004)
- SCN-006 간격표를 다 쓴 결제도 계속 집는다 (FR-002)
- SCN-017 "그런 결제 없음"을 실패로 끝내는 첫 확인이 늦지 않다 (FR-002)
- SCN-008 결제의 간격표를 바꿔도 환불의 간격이 바뀌지 않는다 (FR-007)

## 구현 지시

1. 위 시나리오의 값이 바뀐 기존 테스트부터 새 값으로 고친다. 실제 설정 파일로 만든 결제 정책의 간격, 집은 횟수마다 간격이 지나야 다시 집는 경계, 10초씩 옮기며 집히는 주기가 해당한다. 테스트 이름과 표시 이름에 적힌 간격도 함께 고친다. 간격표를 다 쓴 결제를 확인하는 테스트는 집은 횟수가 새 표의 칸 수(7)보다 큰지 확인한다.
2. "'그런 결제 없음'을 실패로 끝내는 첫 확인이 늦지 않다" 시나리오는 새 테스트로 확인한다. 간격표는 실제 설정 파일로 만든 결제 정책에서 읽고, 판정은 `PgLookupVerdict.decide`에 "그런 결제 없음" 답과 그 확인을 보낸 시각을 넣어 얻는다. 10분 값을 테스트에 직접 적지 않는다. 그래야 판정의 10분이 바뀌어도 테스트가 알아챈다.
3. `application.yml`의 `payment.postprocess.reconcile.intervals`를 `0s,10s,30s,2m,3m,5m,10m`으로 바꾼다. 설정 주석에 3분 칸은 승인 요청부터 10분이 지난 직후에 한 번 확인하려고 둔 값이라는 것을 짧게 더한다.
4. 환불의 간격표, 결제 대사의 주기, 유예는 바꾸지 않는다.
5. spec에 적히지 않은 예외 상황을 만나면 멈추고 `status: blocked`로 끝낸다. 공통 처리로 둘 수 있어 보여도 사용자에게 물어야 한다. 사용자가 공통 처리로 두기로 한 것은 `docs/spec-harness/specs/payment-reconcile-intervals/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 집은 횟수로 간격을 고르는 계산이나 대상 조회문을 바꾸는 것. 이유: 지금 계산이 이미 집은 횟수를 인덱스로 쓰고, 조회문이 바뀌면 잰 실행 계획을 쓸 수 없다.
- 하지 마라: `PgLookupVerdict`의 10분이나 승인을 다시 보내는 10분을 바꾸는 것, 테스트에서 읽으려고 그 공개 범위를 넓히는 것. 이유: 결제사의 승인 만료에서 온 값이고 이 작업의 범위가 아니다.
- 하지 마라: 시나리오·요구·완료 기준·ADR의 내부 식별자(`SCN-###`·`FR-###`·`SC-###`·`ADR-L#`)와 이슈 번호를 코드 주석·테스트 이름에 남기는 것. 이유: spec은 작업 후 보관함으로 옮겨져 코드 독자가 가리키는 곳을 찾지 못한다. 근거가 필요하면 문장으로 적는다.
- 하지 마라: `docs/`의 루트 문서를 고치는 것. 이유: Root Sync 단계에서 한 번에 맞춘다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest --tests 'com.commerce.payment.*'
./gradlew concurrencyTest --tests 'com.commerce.payment.*'
```
