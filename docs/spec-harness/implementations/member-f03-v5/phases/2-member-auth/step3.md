# Step 3 — signup-login

## 목표

가입·로그인을 F03-v5 계약에 맞춘다. 받아들여지면 로그인 번호·토큰 번호를 실은 refresh token을 쿠키로만 주고 `LoginStore`에 로그인을 만든다. 응답은 `LoginEnvelope`이고 오류는 계약 코드다. 옛 refresh token 저장과 옛 재발급은 지우고, 재발급은 step 4가 새로 만든다.

## 관련 문서

- `docs/spec-harness/implementations/member-f03-v5/architecture.md` — "변경 대상", "오류 코드"의 phase 2 행, "쿠키", "가입", "로그인", "로그인 만들기", "예외 및 실패 처리", "요청 검증", "테스트 포인트"
- `docs/spec-harness/implementations/member-f03-v5/data-model.md` — "회원", "refresh token", "그 밖의 규칙"의 7일
- `docs/spec-harness/implementations/member-f03-v5/api-spec.md`, `docs/spec-harness/implementations/member-f03-v5/upstream/openapi.yaml`, `docs/spec-harness/implementations/member-f03-v5/upstream/contract.md`
- `docs/spec-harness/implementations/member-f03-v5/verification.md` — 아래 검증 대상의 확인 방법
- `docs/spec-harness/implementations/member-f03-v5/plan.md` — "원칙 점검"의 "규칙과 다른 점"(가입의 로그인 저장소 장애 로그)
- `docs/conventions/exception.md`, `docs/conventions/logging.md`, `docs/conventions/testing.md`, `docs/conventions/package-structure.md`
- step 1이 만든 `MemberEmail`·`MemberUsername`, step 2가 만든 `LoginStore`, `common/time/ClockConfig`의 `Clock`
- `src/main/java/com/commerce/auth/` — 가입·로그인·발급 usecase, `JwtTokenIssuer`, `AuthController`, `AuthErrorCode`

## 검증 대상

- F03-SCN-001 가입 201의 `accessToken`·`expiresIn`·`member`(역할 `ROLE_USER`)와, 받은 access token으로 로그인이 필요한 요청이 처리된다 (F03-FR-001, F03-FR-006). 받은 쿠키로 재발급하는 부분은 step 4다
- F03-SCN-002 본문에 `role: ROLE_ADMIN`을 실은 가입이 `ROLE_USER`로 가입된다 (F03-FR-001)
- F03-SCN-003 같은 이메일, 대문자만 다른 이메일, 앞뒤 공백이 붙은 이메일의 가입이 `EMAIL_ALREADY_REGISTERED`(409)이고 먼저 가입한 회원이 그대로다 (F03-FR-002)
- F03-SCN-004 같은 이메일(대소문자를 섞어) 가입 10건을 동시에 보내면 201 하나, 나머지 모두 `EMAIL_ALREADY_REGISTERED`, 회원 행 하나 (F03-FR-002)
- F03-SCN-005 슬라이스와 API 통합 부분: 필드별 `INVALID_REQUEST`와 `data`의 사유, 거부된 가입 뒤 회원 행·로그인 키가 없고, 고쳐 보낸 가입과 경계값 가입이 201 (F03-FR-003)
- F03-SCN-006 가입한 이메일을 대문자로, 앞뒤 공백을 붙여 로그인해도 200이고 회원 정보가 가입 응답과 같다 (F03-FR-004, F03-FR-002, F03-FR-006)
- F03-SCN-007 없는 이메일과 틀린 비밀번호의 응답이 상태·본문까지 같은 `INVALID_CREDENTIALS`(401)이고 쿠키가 없고 로그인이 저장되지 않는다 (F03-FR-004)
- F03-SCN-008 가입·로그인의 성공과 거부 응답 본문에 `password`·`refreshToken`이 없고, 성공 응답의 쿠키가 `HttpOnly`·`Secure`·`SameSite=Strict`이다 (F03-FR-006). 재발급·로그아웃 부분은 step 4다
- F03-SCN-015 가입·로그인 쿠키의 `Max-Age`가 604800이다 (F03-FR-007)
- F03-SCN-017 가입·로그인의 access token `exp - iat`가 1800이고 `expiresIn`과 같다. 만료된 access token을 실은 로그인이 필요한 요청이 `UNAUTHORIZED` (F03-FR-008, F03-FR-009)
- F03-SCN-033 로그인 부분: 역할을 DB에서 `ROLE_ADMIN`으로 준 뒤 로그인하면 회원 정보의 역할이 `ROLE_ADMIN`이고 그 access token으로 관리자 기능이 처리된다. 거둔 뒤 로그인하면 `ROLE_USER`이고 관리자 기능이 `FORBIDDEN` (F03-FR-012)
- F03-SCN-037 회원을 저장한 뒤 로그인 저장이나 토큰 발급이 실패하면 `MEMBER_CREATED_WITHOUT_LOGIN`(500)이고 `Set-Cookie`가 없으며, 발급이 실패하면 `LoginStore.create`를 부르지 않고, 그 이메일·비밀번호로 로그인된다 (F03-FR-014)
- F03-SCN-043 입력 오류·이미 가입된 이메일은 `MEMBER_CREATED_WITHOUT_LOGIN`이 되지 않고, `MEMBER_CREATED_WITHOUT_LOGIN`을 받은 이메일로 다시 가입하면 `EMAIL_ALREADY_REGISTERED` (F03-FR-014)
- F03-SCN-048 앞뒤 공백이 있는 이름은 공백을 뗀 값으로 답하고, 앞뒤 공백이 있는 비밀번호는 같은 값으로만 로그인된다 (F03-FR-003, F03-FR-004)
- F03-SCN-049 가입·로그인 부분: 로그인 저장소를 실패시킨 동안 맞는 로그인은 `LOGIN_UNAVAILABLE`(503)이고 `Set-Cookie`가 없다. 같은 동안 처음 쓰는 이메일의 가입은 `MEMBER_CREATED_WITHOUT_LOGIN`이고 저장소가 돌아온 뒤 로그인된다 (F03-FR-018, F03-FR-014)
- F03-SCN-056 이메일이 비었거나 공백뿐인 로그인, 비밀번호가 빈 로그인은 `INVALID_REQUEST`. 공백만 있는 비밀번호, 형식 아닌 이메일, 51자 이메일, 7자·21자 비밀번호의 로그인은 없는 이메일과 같은 `INVALID_CREDENTIALS` (F03-FR-004)
- P-SCN-003 로그인 부분: 로그인 저장소가 명령을 실행하지 못하고 실패하면 `LOGIN_UNAVAILABLE`이고 쿠키를 바꾸지 않으며, 돌아온 뒤 다시 로그인된다 (F03-FR-018)
- P-SCN-004 커밋 결과를 알 수 없는 회원 저장 DB 오류의 가입은 `INTERNAL_ERROR`. 회원이 커밋된 뒤 로그인 저장소가 실패한 가입은 `MEMBER_CREATED_WITHOUT_LOGIN`이고 adapter WARN과 예외 처리기 ERROR가 하나씩 남는다 (F03-FR-014)
- P-SCN-007 로그인 비밀번호가 8~20자가 아니면 bcrypt를 부르지 않고 `INVALID_CREDENTIALS`. 21자, 앞 20자가 가입한 비밀번호와 같은 긴 값, 3바이트 글자 20자·이모지 10개 비밀번호의 마지막 글자만 다른 값 (F03-FR-004)
- P-SCN-008 가입·로그인 부분: 성공·거부·실패 로그에 비밀번호·refresh token·access token·이메일 원문이 없다 (P-FR-004)
- P-SCN-009 로그인 부분: 회원 조회 실패와 토큰 발급 실패는 `INTERNAL_ERROR`이고 `LOGIN_UNAVAILABLE`이 아니다 (F03-FR-015)

## 구현 지시

1. 위 시나리오를 테스트로 옮기는 것부터 한다. 시나리오에 적힌 값과 경계를 그대로 쓴다. 실패 주입과 로그 확인은 `architecture.md` "테스트 포인트"를 따른다. 동시 가입은 실제 MySQL에서 `concurrency` 태그로 확인한다.
2. refresh token에 `sid`·`jti`를 싣고 `data-model.md` "refresh token" 표를 따른다. 발급 시각은 `Clock`으로 잰다. 유효 시간은 프로필별 `jwt.*.expiration`에서 읽고 `expiresIn`과 쿠키 `Max-Age`도 이 값에서 만든다.
3. 가입·로그인은 `architecture.md` "가입"·"로그인"·"로그인 만들기"의 순서를 따른다. 발급을 모두 끝낸 뒤 `LoginStore.create`를 부른다. 가입 usecase에는 트랜잭션을 두지 않는다.
4. 요청 검증은 `architecture.md` "요청 검증" 표를 따른다. presentation의 사용자 정의 제약이 step 1의 예외 없는 판정(이메일·이름 형식, 비밀번호 길이)을 부르고, 사유 문구는 필드마다 하나다. 로그인의 형식·길이 판정과 회원 조회도 step 1의 `MemberEmail`과 비밀번호 길이 판정을 쓴다.
5. 응답은 `LoginEnvelope`(`accessToken`·`expiresIn`·`member`)이고 refresh token은 `architecture.md` "쿠키"의 속성으로만 준다. 응답에 `Authorization` 헤더를 싣지 않는다. 가입·로그인은 요청의 쿠키를 읽지 않는다.
6. 오류 코드는 `architecture.md` "오류 코드"에서 `INVALID_CREDENTIALS` 행과 `MEMBER_CREATED_WITHOUT_LOGIN` 행을 바꾸거나 더한다.
7. 옛 `RefreshTokenStore`와 그 Redis adapter, 옛 재발급 엔드포인트·usecase·요청 DTO와 그 테스트를 지운다.
8. 로그는 `architecture.md` "예외 및 실패 처리"의 "로그"를 따른다.
9. 구현 중 이 문서와 설계 문서에 없는 예외를 만나면 `docs/conventions/exception.md` "공통 처리를 먼저 고른다"를 따른다. 공통 처리로 두었으면 `docs/spec-harness/implementations/member-f03-v5/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 회원 등록 트랜잭션 안에서 Redis를 부르지 마라. 이유: 커밋된 회원과 로그인의 실패를 가를 수 없다(`plan.md` "원칙 점검").
- 하지 마라: 가입에서 `LOGIN_UNAVAILABLE`을 그대로 내보내지 마라. 이유: 계약이 가입의 그 실패를 `MEMBER_CREATED_WITHOUT_LOGIN`으로 정했다.
- 하지 마라: 로그인의 회원 조회 실패·토큰 발급 실패를 `LOGIN_UNAVAILABLE`로 바꾸지 마라. 이유: `LOGIN_UNAVAILABLE`은 `LoginStore` 호출 실패뿐이다.
- 하지 마라: 형식·길이를 어긴 로그인에 회원을 찾거나 bcrypt를 부르지 마라. 이유: 없는 이메일과 응답이 같아야 하고 긴 비밀번호의 잘림을 피한다.
- 하지 마라: 응답 본문에 `refreshToken`·`password`를 싣지 마라. 이유: 계약이 refresh token을 쿠키로만 주고받게 한다.
- 하지 마라: 재발급·로그아웃을 이 step에서 만들지 마라. 이유: step 4가 `rotate`·`end`와 함께 만든다.
- 하지 마라: 루트 문서와 `upstream/`을 고치지 마라. 이유: 루트 문서는 Root Sync에서 한 번에 고치고, `upstream/`은 읽기만 한다.
- 하지 마라: `docs/conventions/exception.md` "공통 처리를 먼저 고른다"가 멈추고 물으라고 한 예외(돈이 오가는 흐름, `docs/conventions/spec-constitution.md`의 위험영역 넷, 기능 spec·계약과 부딪힘, 돈·데이터·권한에 피해가 남음)를 공통 처리로 두지 마라. 이유: 사용자 확인이 필요하다. `blocked`로 끝낸다.
- 하지 마라: 코드·테스트 이름·주석에 `FR-###`·`SCN-###` 같은 식별자를 남기지 마라. 이유: spec이 `_archive`로 옮겨지면 뜻을 잃는다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew concurrencyTest
# expect: 1
test -f src/main/java/com/commerce/auth/application/port/RefreshTokenStore.java
# expect: 1
grep -rnE '"(AUTH-401-1|MEMBER-409)"' src
```
