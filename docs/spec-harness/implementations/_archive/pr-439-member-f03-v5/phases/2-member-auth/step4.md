# Step 4 — reissue-logout

## 목표

재발급과 로그아웃을 F03-v5 계약에 맞춘다. 재발급은 쿠키의 refresh token만 읽어 `LoginStore.rotate`의 교체·보류·끝냄으로 답하고, 로그아웃은 만료와 관계없이 그 로그인을 끝낸다. 토큰 검증 실패와 재사용으로 끝낸 로그인을 로그로 가른다.

## 관련 문서

- `docs/spec-harness/implementations/member-f03-v5/architecture.md` — "변경 대상", "오류 코드"의 `REFRESH_TOKEN_REJECTED` 행, "쿠키", "재발급", "로그아웃", "보호된 요청", "예외 및 실패 처리", "테스트 포인트"
- `docs/spec-harness/implementations/member-f03-v5/data-model.md` — "로그인", "refresh token", "상태 전이"(결과 셋과 "시각", "그 밖의 규칙")
- `docs/spec-harness/implementations/member-f03-v5/api-spec.md`, `docs/spec-harness/implementations/member-f03-v5/upstream/openapi.yaml`, `docs/spec-harness/implementations/member-f03-v5/upstream/contract.md`
- `docs/spec-harness/implementations/member-f03-v5/verification.md` — 아래 검증 대상의 확인 방법과 끝의 동시 요청 목록
- `docs/spec-harness/implementations/member-f03-v5/plan.md` — "원칙 점검"의 "규칙과 다른 점"(토큰 검증 실패 로그, 재사용으로 끝낸 로그인 로그)
- `docs/conventions/exception.md`, `docs/conventions/logging.md`, `docs/conventions/testing.md`("동시성 테스트 작성 규칙"), `docs/conventions/package-structure.md`
- step 2의 `LoginStore`, `common/time/ClockConfig`의 `Clock`, step 3의 발급·쿠키·`LoginEnvelope`
- `src/main/java/com/commerce/auth/infrastructure/jwt/JwtTokenValidator.java`, `src/main/java/com/commerce/common/security/filter/TokenAuthenticationFilter.java`, `src/main/java/com/commerce/common/log/filter/TraceIdFilterConfig.java`

## 검증 대상

- F03-SCN-001 재발급 부분: 가입으로 받은 쿠키로 재발급 200 (F03-FR-001, F03-FR-006)
- F03-SCN-008 재발급·로그아웃 부분: 성공과 거부 응답 본문에 `password`·`refreshToken`이 없고 성공 쿠키가 `HttpOnly`·`Secure`·`SameSite=Strict` (F03-FR-006)
- F03-SCN-009 쿠키 없이 본문이나 헤더에만 refresh token을 실은 재발급은 `REFRESH_TOKEN_REJECTED`, 그렇게 보낸 로그아웃 뒤에도 그 로그인의 쿠키로 재발급된다 (F03-FR-006, F03-FR-016)
- F03-SCN-010 같은 회원이 두 번 로그인해 받은 두 쿠키가 각각 세 번씩 이어 재발급된다 (F03-FR-005)
- F03-SCN-011 API 통합 부분: 한 로그인을 로그아웃해도 다른 로그인이 재발급된다 (F03-FR-005, F03-FR-008, F03-FR-010)
- F03-SCN-012 재발급 응답에 새 access token·새 쿠키·지금의 회원 정보가 오고, 앞 쿠키로 다시 보내면 `REFRESH_TOKEN_REJECTED`, 새 쿠키로는 재발급된다 (F03-FR-007)
- F03-SCN-013 같은 refresh token의 재발급 10건을 동시에 보내면 200 하나, 나머지 `REFRESH_TOKEN_REJECTED`이고 거부에 `Set-Cookie`가 없으며 받아들여진 쿠키로 재발급된다 (F03-FR-007)
- F03-SCN-015 재발급 쿠키의 `Max-Age`가 604800이다 (F03-FR-007)
- F03-SCN-016 TTL이 지난 로그인의 재발급은 `REFRESH_TOKEN_REJECTED`, 7일이 지난 refresh token은 거부된다 (F03-FR-008)
- F03-SCN-017 재발급 부분: access token `exp - iat`가 1800이고 `expiresIn`과 같다 (F03-FR-008, F03-FR-009)
- F03-SCN-022 로그아웃 200이 `Max-Age=0` 쿠키를 싣고, 그 쿠키의 재발급은 `REFRESH_TOKEN_REJECTED`, 같은 이메일·비밀번호로 다시 로그인된다 (F03-FR-010)
- F03-SCN-023 재발급으로 바뀌기 전의 쿠키로 로그아웃하면 200이고 새 쿠키의 재발급은 `REFRESH_TOKEN_REJECTED` (F03-FR-010)
- F03-SCN-024 같은 로그인의 재발급과 로그아웃을 동시에 여러 번 보내면 로그아웃은 모두 200이고, 모든 응답 뒤 앞 쿠키·새 쿠키 모두 `REFRESH_TOKEN_REJECTED` (F03-FR-010)
- F03-SCN-025 이미 로그아웃한 쿠키로, 쿠키 없이, 같은 쿠키로 두 번 로그아웃해도 200이고 다른 로그인은 재발급된다 (F03-FR-010)
- F03-SCN-033 재발급 부분: 역할을 DB에서 `ROLE_ADMIN`으로 바꾼 뒤 재발급하면 회원 정보의 역할이 `ROLE_ADMIN`이고 그 access token으로 관리자 기능이 처리된다 (F03-FR-012)
- F03-SCN-040 만료·잘못된·없는 access token을 실은 상품 조회·가입·로그인·재발급·로그아웃이 토큰 없이 보낸 것과 같이 컨트롤러에 닿는다 (F03-FR-016)
- F03-SCN-041 서버가 서명하지 않은 값, 고친 값, access token, 빈 값을 쿠키에 실은 재발급과 쿠키 없는 재발급이 `REFRESH_TOKEN_REJECTED`, 같은 값들로 보낸 로그아웃이 200이고 그 회원의 로그인이 재발급된다 (F03-FR-016, F03-FR-007, F03-FR-010)
- F03-SCN-042 모든 엔드포인트의 거부와 503·500 응답, `MEMBER_CREATED_WITHOUT_LOGIN`에 `Set-Cookie`가 없고, 로그인 저장소가 실패한 로그아웃을 다시 보내 200을 받으면 그 쿠키의 재발급이 `REFRESH_TOKEN_REJECTED` (F03-FR-006, F03-FR-010)
- F03-SCN-044 재발급이 받아들여진 뒤 앞 쿠키는 거부되고, 교체를 실행한 뒤 예외를 던지게 한 재발급이 `LOGIN_UNAVAILABLE`을 받은 뒤에도 앞 쿠키는 거부된다 (F03-FR-007, F03-FR-009, F03-FR-015, F03-FR-018)
- F03-SCN-045 유효한 refresh token 쿠키를 실은 로그인·가입이 싣지 않았을 때와 같이 받아들여지고 앞의 로그인도 그대로 재발급된다 (F03-FR-017)
- F03-SCN-049 재발급·로그아웃 부분: 로그인 저장소를 실패시킨 동안 유효한 쿠키의 재발급·로그아웃은 `LOGIN_UNAVAILABLE`(503)이고 `Set-Cookie`가 없다 (F03-FR-018, F03-FR-014)
- F03-SCN-052 `DEL`을 실행한 뒤 예외를 던지게 한 로그아웃이 `LOGIN_UNAVAILABLE`을 받고, 다시 보낸 로그아웃은 200이며 그 쿠키의 재발급은 `REFRESH_TOKEN_REJECTED` (F03-FR-018, F03-FR-010)
- F03-SCN-058 B가 재발급을 받고 시계를 끝냄 쪽으로 옮긴 뒤 A가 같은 앞 쿠키로 재발급하면 `REFRESH_TOKEN_REJECTED`이고 본문 전체가 10초 안 거부와 같으며, B의 쿠키도 거부되고 다른 로그인은 재발급되고, 재사용 WARN이 하나 남는다. 같은 경우를 동시에 여러 번 되풀이해도 A가 응답을 받은 뒤 B의 어느 쿠키로도 재발급이 거부된다 (F03-FR-007, F03-FR-005)
- F03-SCN-059 a→b→c 직후 a로 재발급하면 `REFRESH_TOKEN_REJECTED`이고 본문 전체가 F03-SCN-012의 거부와 같으며, c도 거부되고 다른 로그인은 재발급되고 재사용 WARN의 지난 시간이 빈 값이다. 시계를 1분 옮긴 뒤 a→b로 두 `exp`를 벌리고 a의 `exp` 이상 b의 `exp` 미만으로 옮겨 a로 재발급하면 거부되고 b로는 재발급된다 (F03-FR-007, F03-FR-005)
- P-SCN-003 재발급·로그아웃 부분: 로그인 저장소가 명령을 실행하지 못하고 실패하면 `LOGIN_UNAVAILABLE`이고 쿠키를 바꾸지 않으며, 돌아온 뒤 같은 쿠키로 재발급·로그아웃된다. 명령이 실행된 뒤의 실패는 F03-SCN-044·F03-SCN-052가 확인한다 (F03-FR-018)
- P-SCN-008 재발급·로그아웃 부분: 성공·거부·실패 로그에 비밀번호·refresh token·access token·이메일 원문이 없다 (P-FR-004)
- P-SCN-009 재발급 부분: 회원을 읽다 DB가 실패하거나 토큰 발급이 실패하면 `INTERNAL_ERROR`이고 같은 쿠키로 다시 재발급된다 (F03-FR-007, F03-FR-015)
- P-SCN-010 자기 만료 시각이 지난 refresh token이라도 서명 확인을 통과하면 로그아웃으로 그 로그인을 끝낸다 (F03-FR-010)
- P-SCN-012 단위 부분: 끝냄의 지난 시간이 빈 값이면 재사용 WARN에 빈 값으로 실린다 (F03-FR-007)
- 설계 확인(`architecture.md` "예외 및 실패 처리"의 토큰 검증 실패 로그): access token과 refresh token의 검증 실패마다 원인(서명·형식, 만료, 빈 값, `type`, 회원 번호, 역할, `sid`, `jti`)을 가르는 WARN이 하나 남고 토큰은 실리지 않는다. 단위

## 구현 지시

1. 위 시나리오를 테스트로 옮기는 것부터 한다. 시나리오에 적힌 값과 경계를 그대로 쓴다. 10초 판정은 `Clock` bean을 옮길 수 있는 것으로 바꿔 끼우고, 끝냄을 기대하면 `architecture.md` "테스트 포인트"대로 10초에 Redis 명령 제한 시간 설정을 더한 만큼 이상 옮긴다. 동시 요청 시나리오는 실제 MySQL·Redis에서 `concurrency` 태그로 확인한다.
2. `/auth/reissue`에만 걸리는 `HIGHEST_PRECEDENCE` 필터가 닿은 때를 `Clock`으로 재 요청 속성에 두고, 컨트롤러가 usecase에 넘긴다. 이 필터는 MDC와 로그를 건드리지 않고 요청을 거부하지 않는다.
3. `RefreshTokenValidator`는 회원 번호·로그인 번호·토큰 번호를 돌려주고, 로그아웃용으로 만료를 무시하고 로그인 번호만 읽는 메서드를 둔다. JWT 검증기는 만료를 `Clock`으로 본다.
4. 재발급은 `architecture.md` "재발급", 로그아웃은 "로그아웃"의 순서를 따른다. 재발급·로그아웃은 쿠키만 읽는다.
5. 오류 코드는 `architecture.md` "오류 코드"대로 `TOKEN_EXPIRED`·`TOKEN_INVALID`·`TOKEN_EMPTY`·`REFRESH_TOKEN_NOT_FOUND`를 `REFRESH_TOKEN_REJECTED` 하나로 바꾼다. 보류와 끝냄은 같은 응답이다.
6. `TokenAuthenticationFilter`의 로그인이 필요 없는 경로에 `/auth/logout`을 더한다(`architecture.md` "보호된 요청").
7. 로그는 `architecture.md` "예외 및 실패 처리"의 "토큰 검증 실패 로그"(지금 없는 `type`·회원 번호·역할·`sid`·`jti` 원인을 더한다)와 "재사용으로 끝낸 로그인 로그"를 따른다. 재사용 WARN은 재발급 usecase가 남기고 토큰을 싣지 않는다.
8. 구현 중 이 문서와 설계 문서에 없는 예외를 만나면 `docs/conventions/exception.md` "공통 처리를 먼저 고른다"를 따른다. 공통 처리로 두었으면 `docs/spec-harness/implementations/member-f03-v5/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 회원 조회와 발급보다 앞에서 `rotate`를 부르지 마라. 이유: 그 실패가 로그인을 바꾸지 않아야 같은 쿠키로 다시 재발급된다.
- 하지 마라: `rotate`·`end`를 실패 뒤 다시 부르지 마라. 이유: 실행됐는지 모르는 명령을 다시 하면 판정이 달라진다.
- 하지 마라: 보류와 끝냄의 응답(상태 코드·본문·헤더)을 다르게 만들지 마라. 이유: 기능 spec이 둘을 같은 거부로 정했다.
- 하지 마라: 본문이나 `Authorization` 헤더의 refresh token을 읽지 마라. 이유: 계약이 쿠키만 읽게 한다.
- 하지 마라: 웹이 재발급을 겹쳐 보내지 않는다고 가정해 검사를 빼지 마라. 이유: 서버는 상대 플랫폼 동작에 기대지 않고 판정대로 처리한다(`data-model.md` "그 밖의 규칙").
- 하지 마라: 동시성 테스트에서 `LoginStore`나 usecase의 분기 결과를 stub으로 정하지 마라. 이유: 경합이 일어나는 곳을 가리면 검증이 되지 않는다(`docs/conventions/testing.md`).
- 하지 마라: CORS를 이 step에서 더하지 마라. 이유: step 5가 맡는다.
- 하지 마라: 루트 문서와 `upstream/`을 고치지 마라. 이유: 루트 문서는 Root Sync에서 한 번에 고치고, `upstream/`은 읽기만 한다.
- 하지 마라: `docs/conventions/exception.md` "공통 처리를 먼저 고른다"가 멈추고 물으라고 한 예외(돈이 오가는 흐름, `docs/conventions/spec-constitution.md`의 위험영역 넷, 기능 spec·계약과 부딪힘, 돈·데이터·권한에 피해가 남음)를 공통 처리로 두지 마라. 이유: 사용자 확인이 필요하다. `blocked`로 끝낸다.
- 하지 마라: 코드·테스트 이름·주석에 `FR-###`·`SCN-###` 같은 식별자를 남기지 마라. 이유: spec이 `_archive`로 옮겨지면 뜻을 잃는다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew concurrencyTest
# expect: 1
grep -rn '"AUTH-' src
```
