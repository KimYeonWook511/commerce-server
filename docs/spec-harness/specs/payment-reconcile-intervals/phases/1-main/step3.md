# Step 3 — not-found-fail-timing-test

## 목표

"그런 결제 없음"으로 답하는 결제를 실패로 끝내는 첫 확인이 승인 요청 뒤 19분 10초보다 늦어지지 않는지 테스트로 지킨다. 판정의 10분 기준이나 결제 간격표 중 하나만 바뀌어 이 확인이 다음 칸으로 밀리면 테스트가 실패해야 한다.

## 관련 문서

- `docs/spec-harness/specs/payment-reconcile-intervals/spec.md`
- `docs/spec-harness/specs/payment-reconcile-intervals/scenarios.md`
- `docs/conventions/testing.md`
- `src/main/resources/application.yml`
- `src/main/java/com/commerce/payment/domain/policy/PgLookupVerdict.java`
- `src/test/java/com/commerce/payment/application/config/PaymentPolicyConfigTest.java`

## 검증 대상

- SCN-017 "그런 결제 없음"을 실패로 끝내는 첫 확인이 더 늦어지지 않는다 (FR-002)

## 구현 지시

1. 위 시나리오를 새 테스트로 확인한다. 간격표는 실제 설정 파일로 만든 결제 정책에서 읽고, 판정은 `PgLookupVerdict.decide`에 "그런 결제 없음" 답과 그 확인을 보낸 시각을 넣어 얻는다. 10분 값을 테스트에 직접 적지 않는다. 그래야 판정의 10분이 바뀌어도 테스트가 알아챈다. 확인을 집는 시각은 주기 시각 그대로 두고 0.05초를 더하지 않는다.
2. 운영 코드와 설정은 바꾸지 않는다.
3. spec에 적히지 않은 예외 상황을 만나면 멈추고 `status: blocked`로 끝낸다. 공통 처리로 둘 수 있어 보여도 사용자에게 물어야 한다. 사용자가 공통 처리로 두기로 한 것은 `docs/spec-harness/specs/payment-reconcile-intervals/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: `PgLookupVerdict`의 10분을 바꾸거나 테스트에서 읽으려고 그 공개 범위를 넓히는 것. 이유: 결제사의 승인 만료에서 온 값이고 이 작업의 범위가 아니다.
- 하지 마라: 시나리오·요구·완료 기준·ADR의 내부 식별자(`SCN-###`·`FR-###`·`SC-###`·`ADR-L#`)와 이슈 번호를 코드 주석·테스트 이름에 남기는 것. 이유: spec은 작업 후 보관함으로 옮겨져 코드 독자가 가리키는 곳을 찾지 못한다. 근거가 필요하면 문장으로 적는다.
- 하지 마라: `docs/`의 루트 문서를 고치는 것. 이유: Root Sync 단계에서 한 번에 맞춘다.

## Acceptance Criteria

```bash
./gradlew test
```
