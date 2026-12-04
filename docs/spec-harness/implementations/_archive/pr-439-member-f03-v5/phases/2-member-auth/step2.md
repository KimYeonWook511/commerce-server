# Step 2 — login-store

## 목표

로그인을 Redis에 로그인마다 키 하나로 두고, 만들기·재발급 판정(교체·보류·끝냄)·끝내기를 각각 Redis 명령 하나로 하는 `LoginStore`를 만든다. 시각은 `Clock` bean으로 잰다.

## 관련 문서

- `docs/spec-harness/implementations/member-f03-v5/data-model.md` — "로그인", "상태 전이"(Lua 1~4, "시각", "그 밖의 규칙"), "불변식"
- `docs/spec-harness/implementations/member-f03-v5/adr.md` — ADR-L1과 Redis 관련 결정
- `docs/spec-harness/implementations/member-f03-v5/architecture.md` — "변경 대상"의 `auth/application/port`·`auth/infrastructure` 행, "예외 및 실패 처리"의 `LOGIN_UNAVAILABLE` 기준과 "Redis 실패", "테스트 포인트"
- `docs/spec-harness/implementations/member-f03-v5/verification.md` — 아래 검증 대상의 확인 방법
- `docs/conventions/exception.md` — "Redis 캐시 장애", `docs/conventions/package-structure.md` — "캐시(Redis 등) — port와 구현"
- `docs/spec-harness/implementations/member-f03-v5/plan.md` — "Root Sync 목록"의 `package-structure.md` 두 항목(cache adapter가 장애를 port 예외로 바꾸는 근거)
- `docs/conventions/testing.md`, `docs/conventions/logging.md`
- `src/main/java/com/commerce/auth/infrastructure/cache/RedisRefreshTokenStore.java` — 지금 Redis 저장과 예외 변환
- `src/main/java/com/commerce/common/redis/RedisClientConfig.java`, `src/main/resources/application.yml` — `spring.data.redis.timeout`

## 검증 대상

- P-SCN-011 `create` 직후 키의 만료 시각이 `exp`다. 같은 인자의 `rotate(쿠키 a, 새 b)` 두 번이 모두 교체이고 `jti`는 b, `preJti`는 a다. 그 뒤 10초 안의 `rotate(쿠키 a, 새 c)`는 보류이고 키가 그대로다 (F03-FR-007)
- P-SCN-012 `rotate`의 10초 판정: `rotatedAt`부터 9,999ms 보류·10,000ms 끝냄, 보낸 때부터 10,199ms 보류·10,200ms 끝냄, 제한 시간 500ms면 10,499ms 보류·10,500ms 끝냄, a→b→c 뒤 `rotate(쿠키 a, 새 d)` 끝냄, 끝냄의 지난 시간 값과 빈 값, 끝냄 뒤 다른 로그인은 그대로 (F03-FR-007). 이 step은 통합(Redis) 부분이다
- P-SCN-003 Redis가 명령을 실행하지 못하면 adapter가 `LOGIN_UNAVAILABLE`로 바꾼다 (F03-FR-018). 이 step은 단위(adapter 예외 변환) 부분이다
- F03-SCN-011 한 로그인 키의 TTL이 끝나 없어져도 다른 로그인은 그대로다 (F03-FR-005, F03-FR-008, F03-FR-010). 이 step은 통합(Redis) 부분이다
- F03-SCN-016 `rotate`가 교체하면 키의 만료 시각이 새 `exp`가 되고, 한 번도 재발급하지 않은 로그인은 `create`의 `exp`가 만료 시각이다. 키가 없는 로그인의 `rotate`는 보류다 (F03-FR-008). 이 step은 통합(Redis) 부분이다

## 구현 지시

1. 위 시나리오를 테스트로 옮기는 것부터 한다. 시나리오에 적힌 값과 경계를 그대로 쓴다. 시각은 `Clock`을 옮겨 주고 실제로 기다리지 않는다. 제한 시간 500ms 경우는 그 설정으로 띄운 별도 컨텍스트에서 확인한다.
2. `Clock`은 이미 있는 `common/time/ClockConfig`의 bean을 주입받아 쓴다. 새 `Clock` bean을 만들지 않는다.
3. `auth/application/port`에 `LoginStore`를 둔다. 메서드는 `create(sid, jti, exp)`, `rotate(sid, 쿠키의 jti, 새 jti, 닿은 때, exp)`, `end(sid)`다. `rotate`의 결과는 교체·보류·끝냄이고 끝냄은 지난 밀리초(없으면 빈 값)를 함께 돌려준다. port는 Redis 키를 모른다.
4. `auth/infrastructure/cache`에 Redis adapter를 둔다. 키·필드·TTL은 `data-model.md` "로그인", 판정은 "상태 전이"의 Lua 1~4를 그대로 따른다. `create`와 `rotate`는 각각 Lua 한 번, `end`는 `DEL` 한 번이다.
5. 받아들인 때는 adapter가 Lua를 보내기 직전 `Clock` 시각에 `spring.data.redis.timeout` 값을 더해 정한다. 제한 시간 값은 설정에서 읽고 숫자로 박지 않는다.
6. adapter는 `DataAccessException`(응답 시간 초과 포함)을 잡아 WARN(메시지만)을 남기고 `AuthException(LOGIN_UNAVAILABLE, cause)`로 바꾼다. `AuthErrorCode.REFRESH_STORE_UNAVAILABLE`을 `LOGIN_UNAVAILABLE`(응답 코드 `LOGIN_UNAVAILABLE`, 분류 `UNAVAILABLE`)로 바꾸고 지금 쓰는 곳도 따라 바꾼다.
7. 구현 중 이 문서와 설계 문서에 없는 예외를 만나면 `docs/conventions/exception.md` "공통 처리를 먼저 고른다"를 따른다. 공통 처리로 두었으면 `docs/spec-harness/implementations/member-f03-v5/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 읽은 뒤 앱에서 판정하고 다시 쓰지 마라. 이유: 그 사이 다른 재발급·로그아웃이 끼어들어 결과가 하나로 정해지지 않는다(`plan.md` "복잡도·예외 기록").
- 하지 마라: refresh token 문자열이나 회원 번호를 Redis에 두지 마라. 이유: `data-model.md` "로그인"이 토큰 번호만 둔다.
- 하지 마라: 10초와 제한 시간을 `Clock` 밖 시각(Redis `TIME`, `System.currentTimeMillis()`)으로 재지 마라. 이유: 테스트에서 시각을 옮길 수 없고 설계의 오차 폭이 달라진다.
- 하지 마라: `rotate`를 실패 뒤 다시 부르지 마라. 이유: 실행됐는지 모르는 교체를 다시 하면 판정이 달라진다(`architecture.md` "재발급").
- 하지 마라: 가입·로그인·재발급 흐름과 `RefreshTokenStore`를 바꾸지 마라. 이유: step 3·4가 흐름과 함께 바꾼다. 구현 지시 6의 상수 이름 변경에 따라 옛 adapter의 참조를 고치는 것만 예외다.
- 하지 마라: 루트 문서와 `upstream/`을 고치지 마라. 이유: 루트 문서는 Root Sync에서 한 번에 고치고, `upstream/`은 읽기만 한다.
- 하지 마라: `docs/conventions/exception.md` "공통 처리를 먼저 고른다"가 멈추고 물으라고 한 예외(돈이 오가는 흐름, `docs/conventions/spec-constitution.md`의 위험영역 넷, 기능 spec·계약과 부딪힘, 돈·데이터·권한에 피해가 남음)를 공통 처리로 두지 마라. 이유: 사용자 확인이 필요하다. `blocked`로 끝낸다.
- 하지 마라: 코드·테스트 이름·주석에 `FR-###`·`SCN-###` 같은 식별자를 남기지 마라. 이유: spec이 `_archive`로 옮겨지면 뜻을 잃는다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
```
