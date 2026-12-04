# Architecture: member-f03-v5

> 총괄 설계는 `plan.md`, 시스템의 현재 구조는 루트 `docs/architecture.md`다.

---

## 개요

인증 흐름 넷(가입·로그인·재발급·로그아웃)을 F03-v5 계약에 맞추고, 공통 오류 코드와 CORS를 모든 API에 둔다. 레이어 배치는 `docs/conventions/package-structure.md`를 따른다.

## 변경 대상

| 자리 | 바뀌는 것 |
| --- | --- |
| `member/domain` | 값 객체 `MemberEmail`·`MemberUsername`(`data-model.md` "회원"). `Member.createUser`가 이 두 값 객체를 받는다. `MemberErrorCode.DUPLICATE_EMAIL`의 코드를 `EMAIL_ALREADY_REGISTERED`로 |
| `member/infrastructure/persistence` | 저장 adapter가 `uk_member_email` 위반을 `EMAIL_ALREADY_REGISTERED`로 바꾼다 |
| `auth/application/port` | `RefreshTokenStore`를 `LoginStore`로 바꾼다. refresh token 검증 port `RefreshTokenValidator`가 회원 번호·로그인 번호·토큰 번호를 돌려주고, 로그아웃용으로 만료를 무시하고 로그인 번호만 읽는 메서드를 더한다. 발급 port `TokenIssuer`가 refresh token에 로그인 번호·토큰 번호를 싣는다. 둘 다 auth의 port이고 access token을 보는 `common.security`의 `TokenValidator`와 다르다 |
| `auth/application/usecase` | 가입·로그인·재발급을 바꾸고 로그아웃을 더한다. 가입·로그인·재발급은 결과 타입 하나(회원 정보·access token·유효 시간 초·refresh token)를 쓴다 |
| `auth/infrastructure` | Redis `LoginStore` adapter, JWT 발급·검증. refresh token의 발급 시각·만료 판정은 `Clock` bean으로 한다. 유효 시간은 `application.yml`의 `jwt.*.expiration` 한 곳에 30분·7일로 두고 `expiresIn`과 쿠키 `Max-Age`도 이 값에서 만든다 |
| `auth/presentation/http` | 요청 검증, 응답 DTO(`accessToken`·`expiresIn`·`member`), refresh token 쿠키 읽기·쓰기·지우기, `POST /auth/logout`, 재발급 요청이 닿은 때를 재는 필터 |
| `common/exception` | 공통 오류 코드 이름(아래 "오류 코드") |
| `common/security` | 필터의 401 코드를 `UNAUTHORIZED` 하나로, 로그인이 필요 없는 경로에 `/auth/logout`. `FORBIDDEN`은 지금처럼 `AuthorizationInterceptor`가 `@RequireRole`을 보고 낸다 |
| `common/web` (새로) | CORS 필터와 허용 origin 설정 |
| `common/time` (새로) | auth가 쓰는 `Clock` bean |

## 설계 방향

### 오류 코드

`ErrorCode.getCode()`가 응답의 `code`다. 예외 처리기의 로그는 enum 상수 이름을 남겨 같은 응답 코드의 원인을 가른다. phase 칸은 그 행을 바꾸는 phase다(`plan.md` "Phase 구성").

| 지금 | 바뀐 뒤 응답 코드 | 자리 | phase |
| --- | --- | --- | --- |
| `COMMON-400` | `INVALID_REQUEST` | `CommonErrorCode.INVALID_REQUEST` | 1 |
| `COMMON-500`, `COMMON-500-1`·`-2`·`-3` | `INTERNAL_ERROR` | `CommonErrorCode`의 네 상수를 그대로 두고 코드만 바꾼다 | 1 |
| `AUTH-401` | `UNAUTHORIZED` | `SecurityErrorCode.UNAUTHORIZED` | 1 |
| `AUTH-403` | `FORBIDDEN` | `SecurityErrorCode.FORBIDDEN` | 1 |
| `AUTH-401-2`·`-3`·`-4`(보호된 요청의 토큰 만료·무효·빈 값) | `UNAUTHORIZED` | 필터가 검증 실패를 모두 `SecurityErrorCode.UNAUTHORIZED`로 답한다. 원인은 아래 "예외 및 실패 처리"의 토큰 검증 실패 로그 | 1 |
| `AUTH-401-2`·`-3`·`-4`(재발급의 토큰 만료, 서명·`type`·회원 번호가 틀림, 빈 값) | phase 1 끝까지 그대로, phase 2에서 `REFRESH_TOKEN_REJECTED` | `AuthErrorCode`의 `TOKEN_EXPIRED`·`TOKEN_INVALID`·`TOKEN_EMPTY` | 2 |
| `AUTH-401-1` | `INVALID_CREDENTIALS` | `AuthErrorCode` | 2 |
| `AUTH-401-5`(재발급의 토큰이 저장된 것과 다르거나 없음) | `REFRESH_TOKEN_REJECTED` | `AuthErrorCode.REFRESH_TOKEN_NOT_FOUND` | 2 |
| `AUTH-503-1`(`REFRESH_STORE_UNAVAILABLE`) | `LOGIN_UNAVAILABLE` | `AuthErrorCode.LOGIN_UNAVAILABLE`(분류 `UNAVAILABLE`) | 2 |
| `AUTH-500-1` | `INTERNAL_ERROR` | `AuthErrorCode.INTERNAL_ERROR` | 1 |
| (없음) | `MEMBER_CREATED_WITHOUT_LOGIN` | `AuthErrorCode`(분류 `INTERNAL`) | 2 |
| `MEMBER-409` | `EMAIL_ALREADY_REGISTERED` | `MemberErrorCode.DUPLICATE_EMAIL`. 상수는 그대로 두고 코드만 바꾼다 | 2 |

- 분류 `INTERNAL`이어도 응답 코드는 상수마다 정한다. `MEMBER_CREATED_WITHOUT_LOGIN`처럼 계약에 이름이 있는 서버 오류가 있기 때문이다.
- 쓰이지 않게 되는 `AuthErrorCode` 상수는 그 상수를 마지막으로 쓰던 행의 phase에서 지운다. `UNAUTHORIZED`·`FORBIDDEN`은 phase 1, `TOKEN_EXPIRED`·`TOKEN_INVALID`·`TOKEN_EMPTY`·`REFRESH_TOKEN_NOT_FOUND`는 phase 2에서 `REFRESH_TOKEN_REJECTED` 하나로 바꾼다.
- `MEMBER-404`, `COMMON-409-1`과 다른 도메인의 코드는 바꾸지 않는다.

### 쿠키

- `refreshToken`, `HttpOnly`, `Secure`, `SameSite=Strict`, `Path=/auth`, `Max-Age` 7일.
- 받아들여진 가입·로그인·재발급만 새 값을 싣는다. 받아들여진 로그아웃은 같은 속성에 빈 값과 `Max-Age=0`을 싣는다. 그 밖의 응답에는 `Set-Cookie`가 없다.
- 가입·로그인은 쿠키를 읽지 않는다. 재발급·로그아웃은 쿠키만 읽는다.
- 응답에 `Authorization` 헤더를 싣지 않는다.

### CORS

- `common/web`이 Spring `CorsFilter`를 `TokenAuthenticationFilter`보다 앞(순서 `HIGHEST_PRECEDENCE + 25`)에 등록한다. preflight는 인증 필터에 닿지 않고, 401 응답에도 CORS 헤더가 실린다.
- 허용 origin은 `cors.allowed-origins` 목록이다(`spec.md` "가정"). credentials 허용, 메서드 GET·POST·PUT·PATCH·DELETE, 요청 헤더 모두 허용.
- 목록 밖 Origin을 단 요청은 `CorsFilter`가 403으로 끝낸다. 이 403은 Spring 기본의 본문 없는 응답이고 계약의 `FORBIDDEN`이 아니다. 그래서 다른 origin의 페이지가 쿠키를 실어 보낸 재발급·로그아웃은 로그인을 바꾸지 않는다. `Origin`이 없는 요청은 CORS 대상이 아니다.

## 데이터 흐름

### 가입 `POST /auth/signup` (usecase에 트랜잭션 없음)

1. 요청 검증(아래 "요청 검증"). 어기면 `INVALID_REQUEST`.
2. 이메일·이름을 다듬고 비밀번호를 해시한다.
3. `RegisterMemberService.register`(트랜잭션): 이메일로 먼저 찾아 있으면 `EMAIL_ALREADY_REGISTERED`. 저장 중 유일 제약 위반도 adapter가 같은 예외로 바꾼다. 그 밖의 실패는 커밋됐는지 모르므로 그대로 올라가 `INTERNAL_ERROR`다.
4. 커밋된 뒤 로그인을 만든다(아래 "로그인 만들기"). 여기서 무엇이든 실패하면 usecase가 잡아 cause를 실어 `MEMBER_CREATED_WITHOUT_LOGIN`을 던진다. `LOGIN_UNAVAILABLE`도 잡는다. usecase는 로그를 남기지 않는다.
5. 201, 본문과 쿠키.

### 로그인 `POST /auth/login`

1. 요청 검증. 다듬은 이메일이 비었거나 비밀번호가 없거나 빈 문자열이면 `INVALID_REQUEST`.
2. 이메일을 다듬는다. 형식·길이를 어기거나 비밀번호가 8~20자가 아니면 회원을 찾지 않고 bcrypt를 부르지 않고 `INVALID_CREDENTIALS`. bcrypt를 건너뛰는 기준은 이 단계 하나다.
3. 회원을 찾고 bcrypt로 비교한다. 없거나 틀리면 `INVALID_CREDENTIALS`.
4. 로그인을 만든다. 200, 본문과 쿠키.

### 로그인 만들기 (가입·로그인 공통)

로그인 번호·토큰 번호를 만들어 access token과 refresh token을 발급(서명해 만들기)한 뒤 `LoginStore.create`를 부른다. 저장소를 바꾸는 일을 마지막에 두어, 발급이 실패하면 저장소에 남는 것이 없다.

### 재발급 `POST /auth/reissue`

1. `/auth/reissue`에만 걸리는 가장 앞 순서(`HIGHEST_PRECEDENCE`)의 필터가 닿은 때를 `Clock`으로 재 요청 속성에 두고, 컨트롤러가 usecase에 넘긴다. 이 필터는 MDC를 만지는 가장 바깥 필터(`TraceIdFilter`)보다 앞이라 MDC와 로그를 건드리지 않고, 요청을 거부하지 않는다.
2. usecase가 쿠키의 refresh token을 검증한다(서명 확인·`type`·만료·`sid`·`jti`). 쿠키가 없거나 비었거나 어기면 `REFRESH_TOKEN_REJECTED`.
3. 회원을 회원 번호로 읽는다. 없으면 `REFRESH_TOKEN_REJECTED`.
4. 새 토큰 번호를 만들고, 읽은 회원 정보와 역할로 access token을, 같은 로그인 번호와 새 토큰 번호로 refresh token을 발급한다.
5. `LoginStore.rotate`에 로그인 번호(`sid`), 쿠키의 토큰 번호, 새 토큰 번호, 닿은 때, 새 refresh token의 `exp`를 넘긴다. 받아들인 때는 adapter가 정한다(`data-model.md` "상태 전이"의 "시각"). 결과는 셋이다.
   - 교체: 200, 본문과 쿠키.
   - 보류: `REFRESH_TOKEN_REJECTED`. 로그인을 바꾸지 않는다.
   - 끝냄: `REFRESH_TOKEN_REJECTED`. 바로 직전 refresh token이 잰 시각으로 바뀐 지 10초가 지났거나, 바로 직전보다 앞의 refresh token이라 그 로그인을 끝냈다. usecase가 WARN 하나를 남긴다(아래 "예외 및 실패 처리").

- 회원 DB 실패(3)와 발급 실패(4)는 `rotate`보다 앞이라 로그인을 바꾸지 않는다.
- `rotate`가 실행됐는데 응답 시간이 초과되면 그 로그인은 새 쿠키를 받지 못해 다시 로그인하게 된다(`upstream/spec.md` Edge Cases의 "다시 로그인해야 하는 경우"). 앱은 `rotate`를 다시 부르지 않는다.

### 로그아웃 `POST /auth/logout`

1. 쿠키의 refresh token을 서명 확인만 하고 만료는 무시해 로그인 번호를 읽는다. 쿠키가 없거나, 서명 확인에 실패하거나, `type`이 다르거나, `sid`가 없으면 지울 것이 없어 200이다.
2. 로그인 번호가 있으면 `LoginStore.end`.
3. 200, `data: null`, 쿠키를 지우는 `Set-Cookie`.

### 보호된 요청

`TokenAuthenticationFilter`는 로그인이 필요 없는 경로(`/auth/login`·`/auth/signup`·`/auth/reissue`·`/auth/logout`·`/products`·`/products/**`·`/payments/naverpay/return`)를 토큰을 보지 않고 통과시킨다. 나머지는 토큰이 없거나 검증에 실패하면 `UNAUTHORIZED`다. `/payments/naverpay/return`은 결제 작업의 몫이라 건드리지 않는다.

## 예외 및 실패 처리

- **`LOGIN_UNAVAILABLE`의 기준**: `LoginStore` 호출이 `DataAccessException`(응답 시간 초과 포함)으로 끝난 경우뿐이다. 로그인·재발급의 회원 DB 실패와 토큰 발급 실패는 `INTERNAL_ERROR`다. 받은 토큰의 서명 확인 실패는 장애가 아니라 거부(재발급)나 지울 것 없음(로그아웃)이다. 가입에서는 위 "가입"의 커밋 뒤 로그인 만들기 실패처럼 `MEMBER_CREATED_WITHOUT_LOGIN`이 된다.
- **Redis 실패**: adapter가 `DataAccessException`을 잡아 WARN(메시지만)을 남기고 `AuthException(LOGIN_UNAVAILABLE, cause)`로 바꾼다. 로그인·재발급·로그아웃에서는 예외 처리기가 503으로 답하고 ERROR를 남기지 않는다. 가입에서는 `MEMBER_CREATED_WITHOUT_LOGIN`으로 바뀌어 예외 처리기가 ERROR를 남기므로 adapter WARN과 처리기 ERROR가 하나씩 남는다. 이 갈래와 아래 토큰 검증 실패 로그, 재사용으로 끝낸 로그인 로그가 저장소 규칙과 다른 점은 `plan.md` "원칙 점검"에 적었다.
- **동시 가입**: adapter가 `DataIntegrityViolationException`의 제약 이름이 `uk_member_email`이면 `MemberException(DUPLICATE_EMAIL)`(응답 코드 `EMAIL_ALREADY_REGISTERED`)로 바꾸고, 아니면 그대로 올린다.
- **요청 검증 실패**: `MethodArgumentNotValidException` 처리기가 `data`에 필드 이름을 키로, 사유를 값으로 담는다. 깨진 JSON·타입이 맞지 않는 본문은 `HttpMessageNotReadableException` 처리기가 `INVALID_REQUEST`(`data` 없음)로 답한다. 둘 다 지금 있는 처리기다.
- **토큰 검증 실패 로그**: access token(필터)과 refresh token(재발급·로그아웃)의 검증 실패는 JWT 검증기가 원인(서명·형식, 만료, 빈 값, `type`, 회원 번호, 역할, `sid`, `jti`)마다 WARN 하나를 남긴다. 지금 코드는 서명·형식, 만료, 빈 값에만 남기므로 `type`·회원 번호·역할·`sid`·`jti`에 더한다. 필터·usecase·예외 처리기는 이 실패를 다시 남기지 않는다.
- **재사용으로 끝낸 로그인 로그**: `rotate`가 끝냄을 돌려주면 재발급 usecase가 WARN 하나에 `memberId`, 로그인 번호(`sid`), 쿠키의 refresh token이 바뀐 뒤 닿을 때까지 지난 밀리초(바로 직전보다 앞의 refresh token이면 빈 값)를 남긴다. 이미 재발급으로 바뀐 refresh token으로 재발급이 와서 그 로그인을 끝냈다는 기록이다. 빼앗긴 refresh token일 수도, 응답을 받지 못한 재발급을 10초 넘게 지나 다시 보낸 것일 수도, 탭들의 재발급이 겹친 사이 재발급이 두 번 받아들여진 것일 수도 있다. Redis 응답을 받지 못한 끝냄은 남지 않는다.
- **로그**: 로그인 성공·가입은 `memberId`만 남긴다. 로그인 실패는 이메일을 남기지 않는다. 토큰과 비밀번호를 메시지·MDC에 넣지 않는다.

## 요청 검증

presentation의 사용자 정의 제약이 member 도메인 규칙을 부른다. 사유 문구는 필드마다 하나다.

| 필드 | 통과 조건 |
| --- | --- |
| 가입 `email` | null 아님, 다듬은 값이 형식과 1~50자 |
| 가입 `password` | null 아님, 8~20자 |
| 가입 `username` | null 아님, 다듬은 값이 1~12자 |
| 로그인 `email` | null 아님, 다듬은 값이 비지 않음 |
| 로그인 `password` | null 아님, 빈 문자열 아님 |

본문의 모르는 필드(`role` 등)는 무시한다(Jackson 기본값).

## 테스트 포인트

- 시나리오별 확인 방법은 `verification.md`가 정본이다.
- 동시성 테스트는 실제 MySQL·Redis에서 돈다.
- **로그인 저장소 실패 주입**: API 통합에서 adapter가 쓰는 `StringRedisTemplate`을 spy로 감싸 한 번만 `DataAccessException`(예: `QueryTimeoutException`)을 던지게 하고 다음 요청은 실제 Redis로 보낸다. adapter의 변환과 WARN은 실제 코드로 돈다. 실행되지 않은 실패는 실제 메서드를 부르지 않고 던지고, 실행된 뒤의 실패는 실제 메서드를 부른 뒤 던진다.
- **회원 DB 실패 주입**: API 통합에서 `JpaMemberRepository`를 같은 방식의 spy로 감싸 `DataAccessException`을 던지게 한다.
- **10초 판정**: API 통합과 동시성 테스트에서 `Clock` bean을 시각을 옮길 수 있는 것으로 바꿔 끼운다. 실제로 10초를 기다리지 않는다. JWT 검증기도 이 `Clock`으로 만료를 본다. 바로 직전 refresh token의 끝냄을 기대하면 시계를 10초에 Redis 명령 제한 시간 설정을 더한 만큼 이상(지금 10.2초 이상) 옮긴다. 10초 경계 자체는 P-SCN-012가 확인한다.
- **토큰 발급 실패**는 실제 환경에서 일으키기 어려워 단위 테스트에서 `TokenIssuer`를 mock으로 실패시킨다.
- **여러 계층의 로그 확인**: adapter와 예외 처리기의 로그를 함께 보는 확인은 위 주입을 쓴 API 통합에서 로그를 잡아 본다.
