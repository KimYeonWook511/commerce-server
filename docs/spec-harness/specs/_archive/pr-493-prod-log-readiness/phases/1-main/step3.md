# Step 3 — expired-token-info

## 목표

만료로 실패한 토큰 검증은 INFO로, 나머지 원인은 지금처럼 WARN으로 남긴다.

## 관련 문서

- `docs/spec-harness/specs/prod-log-readiness/spec.md` — FR-005
- `docs/spec-harness/specs/prod-log-readiness/scenarios.md` — SCN-006~009
- `docs/spec-harness/specs/prod-log-readiness/adr.md` — ADR-L1
- `src/main/java/com/commerce/auth/infrastructure/jwt/JwtTokenValidator.java`
- `src/test/java/com/commerce/auth/infrastructure/jwt/JwtTokenValidatorTest.java`

## 검증 대상

- SCN-006 만료된 access token은 INFO로 남는다 (FR-005)
- SCN-007 만료된 refresh token의 재발급은 INFO로 남는다 (FR-005)
- SCN-008 만료가 아닌 검증 실패는 WARN으로 남는다 (FR-005)
- SCN-009 만료된 refresh token으로 로그아웃하면 검증 실패 로그가 없다 (FR-005)

## 구현 지시

1. 네 시나리오를 `JwtTokenValidatorTest`에 옮기는 것부터 시작한다. 발급하고 1801초가 지난 access token과 정확히 7일이 된 refresh token은 INFO 하나를, 나머지 원인은 WARN 하나를 확인한다. 로그아웃에서 만료된 refresh token을 읽을 때 로그가 없음을 확인하는 기존 테스트는 그대로 둔다.
2. `JwtTokenValidator`가 검증 실패 로그를 남기는 자리에서 원인이 `EXPIRED`면 INFO, 아니면 WARN으로 남긴다. 메시지 `토큰 검증 실패 tokenType={} reason={}`는 그대로다.
3. 원인마다 WARN을 남긴다고 적은 주석 두 곳(클래스 설명, `InvalidTokenException` 설명)과 `warn` 메서드의 이름을 바뀐 동작에 맞춘다.

## 주의사항

- 하지 마라: 던지는 예외, 오류 코드, 토큰 검증 순서와 규칙을 바꾸는 것. 이유: 회원에게 보이는 응답과 인증 규칙은 그대로다.
- 하지 마라: 토큰 값을 로그에 넣는 것. 이유: 로그 규칙이 토큰의 평문을 금지한다.
- 하지 마라: spec에 적히지 않은 예외 상황을 스스로 판단해 처리하는 것. 만나면 `status: blocked`로 끝낸다. 사용자가 공통 처리로 두기로 한 것은 `docs/spec-harness/specs/prod-log-readiness/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다. 이유: 기록이 없으면 머지 전 확인에 잡히지 않는다.

## Acceptance Criteria

```bash
./gradlew test --tests 'com.commerce.auth.*' --tests 'com.commerce.common.security.*'
```
