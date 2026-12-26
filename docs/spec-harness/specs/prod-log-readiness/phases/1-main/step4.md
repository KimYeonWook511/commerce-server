# Step 4 — access-log-end-line

## 목표

요청 종료 로그 한 줄만 보고 어느 요청이 어떻게 끝났는지 알 수 있게 한다.

## 관련 문서

- `docs/spec-harness/specs/prod-log-readiness/spec.md` — FR-006
- `docs/spec-harness/specs/prod-log-readiness/scenarios.md` — SCN-010, SCN-011
- `src/main/java/com/commerce/common/log/filter/AccessLogFilter.java`
- `src/test/java/com/commerce/common/log/filter/AccessLogFilterTest.java`

## 검증 대상

- SCN-010 종료 줄에 method·주소·상태·걸린 시간이 있고 쿼리 문자열이 없다 (FR-006)
- SCN-011 처리 중 예외가 나도 종료 줄에 method와 주소가 있다 (FR-006)

## 구현 지시

1. 두 시나리오를 `AccessLogFilterTest`에 옮기는 것부터 시작한다. `GET /products?keyword=shoes`가 200으로 끝나는 경우와 `GET /products/1` 처리 중 예외가 나는 경우를 그대로 쓴다. 이미 있는 테스트로 확인되는 부분은 그 테스트에 단언을 더한다.
2. `AccessLogFilter`의 종료 줄을 `요청 종료 method={} path={} status={} latency={}ms`로 바꾼다. 주소는 시작 줄처럼 `getRequestURI()`를 쓴다.

## 주의사항

- 하지 마라: 쿼리 문자열, 요청·응답 본문을 넣는 것. 이유: 개인정보가 실릴 수 있다.
- 하지 마라: 시작 줄을 바꾸거나 없애는 것. 이유: 끝나지 않은 요청은 시작 줄로만 안다.
- 하지 마라: spec에 적히지 않은 예외 상황을 스스로 판단해 처리하는 것. 만나면 `status: blocked`로 끝낸다. 사용자가 공통 처리로 두기로 한 것은 `docs/spec-harness/specs/prod-log-readiness/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다. 이유: 기록이 없으면 머지 전 확인에 잡히지 않는다.

## Acceptance Criteria

```bash
./gradlew test --tests 'com.commerce.common.log.*'
```
