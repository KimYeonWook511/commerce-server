# 인증/인가 진입점은 common.security leaf가 소유하고, access token 검증 실패는 JWT 검증기가 만료만 INFO로 가려 남기고 common.security의 예외로 던진다

- Status: accepted
- Date: 2026-12-27

## Context

PR#439의 결정 "인증/인가 진입점은 common.security leaf가 소유하고, access token 검증 실패는 JWT 검증기가 common.security의 예외로 던진다"를 대체한다. 그 결정은 JWT 검증기가 원인마다 WARN을 남기게 했다. 만료는 로그인한 회원 누구에게나 정상으로 일어나, 만료 WARN이 쌓이면 위조된 토큰 같은 경고가 묻힌다.

## Decision

바뀐 결정:

- JWT 검증기는 만료로 실패한 검증을 INFO로, 나머지 원인을 WARN으로 하나씩 남긴다. refresh token도 같다.

그대로 남는 결정:

- security 전체를 `com.commerce.common.security`로 옮겨 **leaf**로 둔다. 인증/인가를 웹 진입점에 강제하는 authz shared kernel이며, 자기 웹 구성을 스스로 등록하고, 어떤 도메인·auth·토큰 기술(JWT)도 의존하지 않는다.
- "토큰 → 누구인가"라는 **단 하나의 호출만 port로 역전**한다. `TokenValidator`(port, common.security)를 auth가 JWT로 구현한다(`JwtTokenValidator`, auth → common 한 방향). security는 토큰 기술을 모른다.
- 인가 어휘 **`Role`은 authz leaf(common.security)가 소유**한다. 도메인의 회원 분류(`member.MemberRole`)는 그대로 두고, 둘은 JWT의 role 문자열로만 오간다(발급 시 `name()`, 검증 시 `valueOf`). member 도메인은 순수하게 유지되고, 두 enum은 서로를 직접 참조하지 않는다.
- 필터와 인터셉터가 스스로 판정하는 실패(필터는 토큰 없음, 인터셉터는 권한 부족)는 `SecurityErrorCode`가 낸다. 코드는 `UNAUTHORIZED`·`FORBIDDEN`이다.
- 토큰 만료·무효 등 "토큰을 검증해야 아는" access token 실패는 JWT 검증기가 `SecurityException(SecurityErrorCode.UNAUTHORIZED)`로 port 호출을 넘어 전파한다. 필터가 공통 베이스 `CustomException`으로 받아 세부 사유 없이 `UNAUTHORIZED` 하나로 답한다. 그 밖의 예외는 잡지 않고 전파한다.
- ArchUnit이 "common은 leaf(도메인·auth 무의존)"를 강제한다.
- 클라이언트는 응답 코드로 토큰 만료와 무효를 가를 수 없다. 둘 다 다시 로그인하거나 토큰을 재발급받는다.

### 근거

- 서명은 만료보다 먼저 확인되므로 만료로 실패한 토큰은 서버가 서명한 것이다. 위조를 놓치지 않는다.

### 고려한 대안

- 만료를 DEBUG로 남기기: 운영은 INFO부터 남겨, 만료가 갑자기 늘어난 것을 로그로 알 수 없다.
- 만료 로그를 없애기: 위와 같고, 응답 코드로도 만료와 무효를 가를 수 없어 원인을 알 방법이 없어진다.

## Consequences

- 검증 실패 WARN은 위조·형식 오류처럼 볼 것만 남는다.
- 만료를 세려면 INFO까지 찾아야 한다.
- auth가 common.security의 오류 코드를 쓰지만 방향은 auth → common 그대로라 leaf 규칙은 깨지지 않는다.
