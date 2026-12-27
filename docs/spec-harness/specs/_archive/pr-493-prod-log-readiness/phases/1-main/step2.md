# Step 2 — silence-db-error-logger

## 목표

운영에서 Hibernate의 DB 오류 로거를 꺼, 겹친 가입에도 이메일이 로그에 남지 않게 한다. 처리하지 않은 DB 오류는 지금처럼 예외 처리기의 ERROR로 남는다.

## 관련 문서

- `docs/spec-harness/specs/prod-log-readiness/spec.md` — FR-003, FR-004, SC-002
- `docs/spec-harness/specs/prod-log-readiness/scenarios.md` — SCN-004, SCN-005
- `docs/spec-harness/specs/prod-log-readiness/adr.md` — ADR-L2
- `docs/conventions/testing.md` — 통합 테스트와 태그 규칙
- `docs/conventions/logging.md` — "민감 정보 마스킹"
- `src/main/resources/logback-spring.xml`
- `src/main/java/com/commerce/common/exception/GlobalExceptionHandler.java`
- `src/test/java/com/commerce/member/infrastructure/persistence/MemberRepositoryAdapterIntegrationTest.java`

## 검증 대상

- SCN-004 겹친 가입이 거절돼도 로그에 이메일이 없다 (FR-003, SC-002)
- SCN-005 처리하지 않은 DB 오류는 DB 문구와 함께 ERROR로 남는다 (FR-004)

## 구현 지시

1. 두 시나리오를 실제 MySQL(Testcontainers) 통합 테스트로 옮기는 것부터 시작한다. 이메일은 `dup@example.com`, DB 문구는 `Column 'password' cannot be null`을 그대로 쓴다. 테스트는 `com.commerce.member` 패키지 아래에 두고 `docker` 태그를 붙인다.
2. 테스트가 쓰는 로거 수준은 `logback-spring.xml`의 `prod` `springProfile`에서 읽어 적용한다. `logger`와 `root`의 수준을 모두 적용한다. 테스트 프로필의 `root`는 WARN이라, 그대로 두면 운영에 남는 INFO 로그를 보지 못한다.
3. 겹친 가입에서는 루트 로거로 온 모든 로그를 모아, 메시지와 예외(원인까지)의 문구에 이메일이 없는지 본다.
4. 처리하지 않은 오류에서는 저장하다 난 예외를 `GlobalExceptionHandler`에 넘겨, 500 응답과 ERROR 하나, 그 예외의 원인에 있는 DB 문구를 본다.
5. `logback-spring.xml`의 `prod` 프로필에 `org.hibernate.engine.jdbc.spi.SqlExceptionHelper` 로거를 `OFF`로 더하고, 유니크 제약 위반의 DB 문구에 이메일이 실린다는 이유를 주석 한 줄로 적는다.

## 주의사항

- 하지 마라: 로거 수준을 테스트에 직접 적는 것. 이유: 운영 설정에서 로거를 다시 켜도 테스트가 통과한다.
- 하지 마라: 바꾼 로거 수준과 붙인 appender를 남겨 두는 것. 이유: 같은 JVM의 다른 테스트가 영향을 받는다. 테스트가 끝나면 되돌린다.
- 하지 마라: `local`·`default`·`test` 프로필에서 이 로거를 끄는 것. 이유: 개발 중에는 DB 오류를 바로 보는 편이 낫다.
- 하지 마라: `RegisterMemberService`와 `MemberRepositoryAdapter`를 바꾸는 것. 이유: 겹친 가입의 처리와 응답은 그대로다.
- 하지 마라: spec에 적히지 않은 예외 상황을 스스로 판단해 처리하는 것. 만나면 `status: blocked`로 끝낸다. 사용자가 공통 처리로 두기로 한 것은 `docs/spec-harness/specs/prod-log-readiness/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다. 이유: 기록이 없으면 머지 전 확인에 잡히지 않는다.

## Acceptance Criteria

```bash
./gradlew integrationTest --tests 'com.commerce.member.*'
./gradlew test --tests 'com.commerce.common.log.*' --tests 'com.commerce.common.exception.*'
```
