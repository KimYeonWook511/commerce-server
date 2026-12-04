# ADR (staging): member-f03-v5

> 이 파일은 이번 spec에서 **새로 채택된** 결정만 쌓는 staging 로그다.
> 루트 ADR을 복사해 오지 않는다. 여기 번호(L1, L2…)는 spec 내 임시 번호이며,
> Root Sync 단계에서 결정 하나를 파일 하나로 루트 ADR 폴더에 옮긴다.
> 결정이 없으면 이 파일은 헤더만 두고 비워둔다.
> 탐색만 하고 채택하지 않은 안은 별도 레코드로 만들지 않고, 채택된 결정의 `고려한 대안`에 적는다.

---

## ADR-L1: 로그인마다 Redis 키 하나를 두고 재발급은 Lua 한 번으로 교체·보류·끝냄을 정한다

- 상태: accepted
- 대체하는 루트 ADR: `20260515-pr97-refresh-token-delete-removal.md`

### 배경

refresh token을 회원마다 하나 두어 다른 기기에서 로그인하면 앞 기기의 로그인이 끊겼고, 로그아웃이 없었다. 기능 spec은 로그인마다 따로 이어지고, 겹친 재발급은 하나만 받아들이고, 로그아웃한 로그인은 다시 유효가 되지 않기를 요구한다. 또 재발급으로 바뀌기 전의 refresh token으로 재발급하면 `domain/member.md` 전이대로(바로 직전 refresh token은 바뀐 지 10초가 지났을 때, 바로 직전보다 앞의 것은 바로) 그 로그인을 끝내, 빼앗은 쪽이 먼저 재발급해도 회원의 늦은 재발급으로 끊기게 한다.

### 고려한 대안

- MySQL 로그인 테이블과 조건부 UPDATE: 마이그레이션과 지난 행을 지우는 정리 작업이 더해진다.
- 재발급해도 refresh token을 바꾸지 않는다: 기능 spec이 교체를 요구한다.
- 바뀌기 전의 refresh token이 오면 늘 바로 끝낸다: 같은 기기 탭들의 재발급이 겹치는 흔한 경우에 회원 자신이 로그아웃된다.
- 바뀐 토큰 번호마다 바뀐 시각을 남긴다: 바로 직전보다 앞의 refresh token도 10초를 잴 수 있지만, 저장 구조와 판정이 커진다. 그 차이로 막는 경우(재발급이 두 번 받아들여지는 사이 늦게 닿은 같은 기기의 재발급)는 드물다.
- 바로 직전보다 앞의 refresh token은 거부만 한다: 빼앗은 쪽이 재발급을 한 번 더 해 두면 재사용 감지를 피한다.
- 회원별 로그인 목록(ZSET)을 지금 둔다: 기능 spec이 재사용 때 그 로그인 하나만 끝내기로 해 지금 읽는 곳이 없다. 비밀번호를 바꾸면 모든 기기에서 로그아웃하는 기능이 올 때 더한다.
- 10초를 Redis 서버 시각(`TIME`)으로 잰다: 테스트에서 시각을 옮길 수 없고, 닿은 때 대신 Lua가 돈 때를 재게 된다.

### 결정 내용

- 키 `auth:login:{sid}`는 Hash다. `jti`는 최신 refresh token의 토큰 번호, `preJti`는 바로 직전 refresh token의 토큰 번호, `rotatedAt`은 `preJti`를 `jti`로 바꾼 때다. TTL은 최신 refresh token의 `exp`와 같은 시각(7일). refresh token에 로그인 번호(`sid`)와 토큰 번호(`jti`)를 싣는다.
- 재발급은 Lua 스크립트 한 번이다. 결과는 교체·보류·끝냄이고 판정 순서는 `data-model.md` "상태 전이"가 정본이다. 바로 직전 refresh token이면 잰 시각으로 바뀐 지 10초가 지났을 때만 키를 지워 그 로그인을 끝내고, 바로 직전보다 앞의 refresh token이면 바로 끝낸다. 응답은 보류와 끝냄 모두 `REFRESH_TOKEN_REJECTED`다. 로그인 만들기도 Lua 한 번으로 값과 만료 시각을 함께 쓴다.
- 10초는 앱 서버의 `Clock`으로 잰다. 닿은 때는 요청이 가장 앞 필터에 닿은 때, 받아들인 때는 adapter가 Lua를 보내기 직전 시각에 Redis 명령 제한 시간 설정을 더한 때다.
- 로그아웃은 토큰 번호를 보지 않고 키를 지운다. 사용처가 없어 지웠던 저장소의 지우기 메서드를 다시 둔다.

### 근거

- Redis 명령 하나가 원자적이라 겹친 재발급, 끝냄, 로그아웃이 어느 순서로 와도 결과가 하나다. 7일 만료를 `exp`와 같은 시각의 TTL이 맡아 정리 작업이 없다.

### 결과

- 비밀번호 변경으로 모든 로그인을 끝내는 기능을 더할 때 회원별 로그인 목록을 더할 수 있다. 그 전에 생긴 로그인(최대 7일치)은 목록에 없으므로, 회원의 비밀번호 바꾼 시각보다 먼저 발급된 refresh token을 거부하는 방법을 함께 쓰거나 그 방법만 쓴다.
- Redis가 다시 켜지거나 복원되면 그 사이 생긴 로그인이 없어지거나, 로그아웃·끝냄으로 끝난 로그인이 되살아나거나, 재발급한 로그인이 끊길 수 있다. 기능 spec Edge Cases가 받아들인다.
- 바로 직전 refresh token이 10초 안에만 닿은 경우와, 바뀌기 전의 refresh token이 다시 오지 않는 경우에는 빼앗은 쪽의 로그인이 이어진다. 기능 spec Edge Cases가 받아들인다.
- 잰 시각이 실제와 어긋나 판정이 달라지는 드문 경우가 있다(`data-model.md` "상태 전이"의 "시각"). Redis 명령 제한 시간 설정을 바꾸면 10초 판정을 끝내지 않는 쪽으로 기울이는 폭도 같이 바뀐다.
- 재발급이 두 번 받아들여지는 사이 늦게 닿은 탭의 재발급과, 쿠키보다 먼저 만료된 바뀌기 전의 refresh token은 각각 회원 자신의 로그인을 끝내거나 빼앗은 쪽의 로그인을 끝내지 못한다(`data-model.md` "그 밖의 규칙"). 기능 spec Edge Cases가 받아들인다.
- 끝냄의 응답은 다른 거부와 같아, 이미 재발급으로 바뀐 refresh token으로 재발급이 와서 그 로그인을 끝냈다는 것은 재발급 usecase의 WARN으로만 안다. 그 WARN은 응답을 받지 못한 재발급을 늦게 다시 보낸 때에도 남고, Redis 응답을 받지 못한 끝냄에는 남지 않는다.

## ADR-L2: 인프라 일시 장애는 503으로 답하고, 로그인 저장소 장애는 로그인·재발급·로그아웃에서 `LOGIN_UNAVAILABLE`(503)이다

- 상태: accepted
- 대체하는 루트 ADR: `20261201-pr431-token-store-failure-503.md`, `20261201-pr431-infra-unavailable-503-inheritance.md`, `20261127-pr410-unavailable-not-error-logged.md`

### 배경

인프라 일시 장애는 분류 `UNAVAILABLE`(503)로 답해 왔고, 대신할 경로가 없는 인증 저장소 장애는 잡지 않고 자동 매핑했다. 그래서 로그인 저장소(Redis) 장애는 503 `REFRESH_STORE_UNAVAILABLE`이었고 가입도 503이었다. 기능 spec은 로그인·재발급·로그아웃을 `LOGIN_UNAVAILABLE`(503)로, 회원이 생긴 뒤 로그인을 만들지 못한 가입을 `MEMBER_CREATED_WITHOUT_LOGIN`(500)으로 답하게 한다.

### 고려한 대안

- 장애도 500 `INTERNAL_ERROR`로 답한다: 웹이 잠시 뒤 다시 시도할 장애와 다른 처리 실패를 가르지 못한다.

### 결정 내용

- 인프라 일시 장애는 `ErrorCategory.UNAVAILABLE`(503)이다. `GlobalExceptionHandler`가 `CustomException`을 503으로 자동 매핑하고, 전용 예외 클래스·도메인 전용 advice·공통 인프라 장애 베이스 예외는 두지 않는다.
- 예외의 상속은 잡히지 않고 새어 나갔을 때 자동 응답이 맞는지로 정한다. 대신할 경로가 있어 반드시 잡아야 하는 곳(주문·결제의 멱등 저장소)은 전용 `RuntimeException`을 쓰고, 대신할 경로가 없는 곳(로그인 저장소, 결제사 서킷 거절)은 `CustomException`의 자동 매핑을 쓴다.
- 계약이 다른 응답을 정한 경로는 그 `CustomException`을 잡아 계약의 응답으로 바꾼다. 지금은 가입 하나다(ADR-L3).
- 예외 처리기는 503을 ERROR로 남기지 않는다. 502 등 나머지 5xx와 잡아서 500으로 바꾼 경로는 ERROR와 stack trace로 남긴다.
- 장애는 알아챈 자리가 WARN으로 남긴다. 결제사는 서킷 열림 WARN, Redis는 로그인 저장소 adapter의 WARN이다. 장애 동안 요청마다 같은 원인이라 stack trace 없이 예외 메시지만 싣는다. 규칙 본문은 `docs/conventions/logging.md`에 둔다.
- 로그인 저장소 호출이 실패하면 adapter가 `AuthException(LOGIN_UNAVAILABLE)`로 바꿔 바로 실패시킨다. 로그인·재발급·로그아웃은 503이다. 장애 동안 새 로그인을 만들 수 없다.

### 근거

- 응답은 계약을 따르고, 대신할 경로가 없는 Redis 장애를 503으로 답하는 저장소 규칙과 같다.

### 결과

- 유효한 access token을 가진 회원은 장애의 영향을 받지 않는다.
- Redis가 단일 장애점이다. Sentinel이나 Cluster 구성은 하지 않았고, 로그인 상태와 전이 규칙이 Redis에만 있어 Redis가 멈추면 로그인·재발급·로그아웃이 모두 503이다.
- 503을 받았어도 Redis가 명령을 실행했을 수 있다. 그 결과는 기능 spec Edge Cases를 따른다.
- 결제사·Redis 장애 동안 503 응답은 ERROR를 쌓지 않는다. 가입만 예외라 Redis 장애 동안 가입마다 ERROR가 원인 예외 사슬과 함께 하나씩 남는다.
- 503의 stack trace는 남지 않는다. 직렬화 오류처럼 드문 원인은 가입 경로의 ERROR가 아니면 찾기 어려울 수 있다.
- `UNAVAILABLE` 오류 코드를 더할 때 그것을 알아챈 자리가 WARN을 남기는지 확인한다. 남기지 않으면 그 장애는 로그에 전혀 보이지 않는다.

## ADR-L3: 가입에서 회원이 커밋된 뒤 로그인을 만들지 못하면 `MEMBER_CREATED_WITHOUT_LOGIN`으로 답한다

- 상태: accepted
- 대체하는 루트 ADR: `20261201-pr431-signup-token-after-member-commit.md`

### 배경

가입은 회원 등록을 커밋한 뒤 로그인을 Redis에 만든다. 그 뒤가 실패하면 회원은 생겼는데 일반 서버 오류로 답해, 웹은 가입됐는지 알 수 없었다.

### 고려한 대안

- 회원 등록과 로그인 만들기를 한 트랜잭션처럼 묶는다: DB 트랜잭션은 Redis를 되돌리지 못한다.
- 커밋 뒤 이벤트(`@TransactionalEventListener(AFTER_COMMIT)`)로 로그인을 만든다: 그 실패를 가입 응답에 실을 수 없다.

### 결정 내용

- 가입 흐름에는 트랜잭션을 두지 않고, 회원 등록이 자기 트랜잭션에서 커밋된 뒤 같은 요청 안에서 로그인을 만든다.
- 커밋이 돌아온 뒤의 실패는 토큰 발급 실패와 로그인 저장소 장애를 포함해 `MEMBER_CREATED_WITHOUT_LOGIN`(500)이고 쿠키를 싣지 않는다. 토큰을 먼저 발급하고 로그인 저장을 마지막에 해, 발급이 실패하면 Redis에 남는 것이 없다.
- 등록이 예외로 끝나 커밋됐는지 모르면 `INTERNAL_ERROR`다.

### 근거

- 회원이 생긴 것이 확실할 때만 그 응답을 보내야 웹이 "로그인하라"고 안내할 수 있다.

### 결과

- 커밋되지 않은 회원의 로그인은 Redis에 남지 않는다.
- 가입 흐름에 `@Transactional`을 붙이면 순서가 깨진다. ArchUnit이 usecase의 `@Transactional`을 막는다.
- 이 경로의 로그는 저장소 규칙의 예외 갈래다(`plan.md` "원칙 점검").

## ADR-L4: 응답의 오류 코드는 계약 이름이고 원인은 enum 상수 이름으로 로그에서 가른다

- 상태: accepted
- 대체하는 루트 ADR: 없음

### 배경

응답 `code`가 `도메인-HTTP상태-번호`였다. 기능 spec은 뜻이 드러나는 이름을 쓰고, 계약에 따로 이름이 없는 서버 오류는 `INTERNAL_ERROR` 하나로 답하게 한다.

### 고려한 대안

- 예외 처리기가 분류 `INTERNAL`을 모두 `INTERNAL_ERROR`로 바꾼다: `MEMBER_CREATED_WITHOUT_LOGIN`처럼 500이면서 이름이 다른 계약 코드를 낼 수 없다.

### 결정 내용

- `ErrorCode.getCode()`는 응답 `code` 그대로다. 원인이 여럿인 서버 오류는 enum 상수를 나눠 두고 같은 `INTERNAL_ERROR` 코드를 준다.
- 예외 처리기의 로그는 enum 상수 이름을 남긴다.

### 근거

- 응답과 로그가 한 값에서 나와 따로 매핑할 표가 없다.

### 결과

- 모든 API의 공통 오류 코드 이름이 바뀐다. 다른 도메인의 고유 코드는 그 기능을 맞추는 작업이 바꾼다.

## ADR-L5: refresh token 쿠키는 `/auth` 경로에 `SameSite=Strict`로 두고 웹 origin만 CORS로 허용한다

- 상태: accepted
- 대체하는 루트 ADR: 없음

### 배경

웹과 서버는 같은 사이트의 다른 origin이다. 기능 spec은 refresh token을 HTTPS에서만, 같은 사이트의 요청에만 실리는 쿠키로 주고받기를 요구한다.

### 고려한 대안

- 쿠키 경로 `/`: 모든 API 요청에 refresh token이 실린다.
- `SameSite=Lax`: 다른 사이트에서 들어오는 이동에도 실린다.

### 결정 내용

- 쿠키는 `HttpOnly; Secure; SameSite=Strict; Path=/auth; Max-Age=7일`.
- CORS 필터를 인증 필터 앞에 두고 `cors.allowed-origins`의 origin에만 credentials를 허용한다. 목록 밖 Origin은 403이다.

### 근거

- 쿠키는 `/auth` 아래 요청에만 실린다. 가입·로그인에도 실리지만 읽지 않는다.
- 401 응답에도 CORS 헤더가 있어야 웹이 오류 코드를 읽는다.

### 결과

- 서버 주소에 경로 접두어가 생기면 쿠키 경로도 바꾼다. 웹 주소가 바뀌면 허용 origin 설정을 바꾼다.

## ADR-L6: 유일 제약 위반은 먼저 찾아 거르고, 회원에게 답할 사실인 위반만 persistence adapter가 도메인 예외로 바꾼다

- 상태: accepted
- 대체하는 루트 ADR: `20261201-pr431-unique-violation-find-first.md`, `20261201-pr433-unique-violation-translation-in-adapter.md`

### 배경

유일 제약에 걸리는 값은 정상 흐름에서 겹치는 일이 드물고 조회와 저장 사이의 틈도 좁아, 먼저 찾아 거르고 남은 충돌은 500으로 드러내 왔다. 그중 회원에게 답할 사실인 위반(환불 요청 멱등키, 결제 테이블)은 adapter가 도메인 예외로 바꿨다. 기능 spec은 같은 이메일로 동시에 가입하면 나머지도 이미 가입된 이메일로 답하게 해, 회원 이메일도 여기에 든다.

### 고려한 대안

- 회원 가입의 남은 충돌을 500으로 둔다: 동시 가입의 나머지 요청이 계약에 없는 응답을 받는다.
- 무결성 위반을 통째로 잡는다: 필수값 누락·외래 키 위반 같은 결함이 안전망에 닿지 못한다.

### 결정 내용

- **먼저 찾는다**: 회원 가입, 주문 생성, 장바구니 담기, 재고 복구 메시지 소비, 결제 시작, 환불 생성은 `DB find → 없으면 insert`다.
- **정해진 위반만 adapter가 바꾼다**: 제약 이름을 볼 수 있는 persistence adapter가 무결성 위반을 받아 정해진 제약이면 도메인 예외로 바꾸고, 그 밖은 그대로 올린다. application은 무결성 위반을 잡지 않는다.

  | 제약 | 도메인 예외의 응답 |
  | --- | --- |
  | 회원 `uk_member_email` | `EMAIL_ALREADY_REGISTERED`(409). 가입 usecase는 잡지 않는다 |
  | 환불 `uk_refund_payment_idempotency` | 주문 취소 usecase가 잡아 `ORDER_CANCEL_IN_PROGRESS`로 바꾼다 |
  | 결제 `uk_payment_` 접두어 | 하나의 도메인 예외로 바꾸고 usecase는 잡지 않아 `PAYMENT_REQUEST_IN_PROGRESS`(409) |

- **나머지는 안전망**: 주문 생성·장바구니 담기의 남은 충돌, 필수값 누락·외래 키 위반은 `GlobalExceptionHandler`가 500으로 답한다. 재고 복구 메시지 소비는 HTTP 요청이 아니라 예외를 그대로 전파한다. `DataAccessException` 부모 핸들러가 DAO 예외를 stack trace와 함께 500으로 처리한다.
- **주문 멱등 재요청**: Redis 선점 뒤 DB find로 흡수하고 남은 충돌은 안전망에 맡긴다. Redis를 쓸 수 없으면 선점 없이 DB find부터 한다.
- **정해진 위반이 아니면** 안쪽이 그 예외를 실제로 다루는지로 번역 여부를 정한다. 낙관 락 충돌은 다시 하는 동안 다루지 않으므로 번역하지 않는다. 요청 흐름에서 끝내 실패하면 원래 예외가 공통 처리로 409가 되고, 주문 만료 배치는 건너뛴다.
- 상위 계층이 DAO 추상 예외를 다루는 것은 재시도가 트랜잭션 경계 밖에 있다는 배치를 전제한다.

### 근거

- 사전 조회가 정상적인 중복을 거르고, 회원에게 답할 사실이 있는 충돌만 바뀌어 결함은 안전망에서 드러난다.

### 결과

- 트랜잭션이 짧고 충돌이 드물다는 전제에 기댄다. 새 유일 제약도 이 기준으로 고르고, 충돌이 잦은 곳(캐시가 빈 뒤 몰리는 삽입, 대규모 일괄 처리)은 저장한 뒤 예외를 잡는 방식을 쓴다.
- adapter의 판정은 제약 이름에 기댄다. 이름을 바꾸면 실제 DB를 쓰는 테스트만 잡으므로 adapter를 함께 고친다.
- 결제 테이블에 뜻이 다른 `uk_payment_` 제약을 더하면 같은 예외로 접힌다.
- 승인 반려도 환불을 저장하지만 이 예외를 따로 잡지 않는다. 테스트만 부르는 재고의 낙관 락 재시도는 끝내 실패하면 도메인 예외로 바꾼다.
- application이 무결성 위반을 잡지 않는 것은 ArchUnit(`integrityViolationIsTranslatedInAdapter`)이 막는다.

## ADR-L7: 인증·인가 진입점은 `common.security` leaf가 소유하고, 토큰 검증 실패는 필터가 `UNAUTHORIZED` 하나로 답한다

- 상태: accepted
- 대체하는 루트 ADR: `20260711-pr287-security-common-leaf.md`

### 배경

인증·인가 진입점이 도메인을 역참조해 패키지 사이클이 있어 `common.security`를 leaf로 옮겼다. 필터는 토큰 만료·무효마다 auth의 코드를 그대로 내보냈는데, 기능 spec은 로그인이 필요한 요청의 토큰 문제를 모두 `UNAUTHORIZED`로 답하게 한다.

### 고려한 대안

- 필터가 auth의 코드를 그대로 내보내고 그 코드들의 이름만 `UNAUTHORIZED`로 바꾼다: 같은 코드를 내는 상수가 auth에 여럿 남는다.

### 결정 내용

- 인증·인가 진입점(필터, 인가 인터셉터, 인증 컨텍스트, argument resolver)은 `com.commerce.common.security` leaf에 두고 도메인·auth·JWT에 의존하지 않는다. 자기 웹 구성(필터·인터셉터 등록)은 스스로 등록한다.
- "토큰 → 누구인가" 호출 하나만 port(`TokenValidator`)로 뒤집고 auth가 JWT로 구현한다(`JwtTokenValidator`).
- 인가 어휘 `Role`은 `common.security`가 소유한다. 회원 분류 `member.MemberRole`과는 JWT의 role 문자열로만 오간다.
- 진입점이 판정하는 실패는 `SecurityErrorCode`가 낸다. 토큰이 없거나 검증에 실패하면 필터가 `UNAUTHORIZED`(401), 권한이 없으면 `AuthorizationInterceptor`가 `FORBIDDEN`(403)이다. 검증 실패의 원인은 JWT 검증기가 WARN 하나로 남긴다.
- ArchUnit이 "common은 도메인·auth에 의존하지 않는다"를 강제한다.

### 근거

- 가장 많이 의존받는 인가 진입점이 leaf라 안정적이고, 응답 코드는 계약 이름 하나로 모인다.

### 결과

- member 도메인이 `common.security.Role`에 의존한다. `Role`은 동작 없는 enum이라 받아들인다.
- 토큰 만료와 무효는 응답으로 가를 수 없고 JWT 검증기의 WARN으로만 가른다.
