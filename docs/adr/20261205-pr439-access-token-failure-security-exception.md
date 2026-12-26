# 인증/인가 진입점은 common.security leaf가 소유하고, access token 검증 실패는 JWT 검증기가 common.security의 예외로 던진다

- Status: superseded by [20261227-pr493-expired-token-info-log](20261227-pr493-expired-token-info-log.md)
- Date: 2026-12-05

## Context

PR#437의 결정 "인증/인가 진입점은 common.security leaf가 소유하고, 토큰 인증만 port로 역전한다"를 대체한다. 그 결정에서 access token 검증 실패는 auth의 `AuthException`(`TOKEN_EXPIRED`·`TOKEN_INVALID`·`TOKEN_EMPTY`)으로 port를 넘어 전파됐다. 이번 작업에서 refresh token의 검증 실패는 재발급 응답 `REFRESH_TOKEN_REJECTED` 하나로 모였고, 두 토큰이 같이 쓰던 세 상수는 지워졌다. 그래서 access token 검증 실패는 필터가 답하는 `UNAUTHORIZED` 그대로를 JWT 검증기가 던진다. 원인은 응답이 아니라 JWT 검증기의 WARN으로 가른다.

## Decision

- security 전체를 `com.commerce.common.security`로 옮겨 **leaf**로 둔다. 인증/인가를 웹 진입점에 강제하는 authz shared kernel이며, 자기 웹 구성을 스스로 등록하고, 어떤 도메인·auth·토큰 기술(JWT)도 의존하지 않는다.
- "토큰 → 누구인가"라는 **단 하나의 호출만 port로 역전**한다. `TokenValidator`(port, common.security)를 auth가 JWT로 구현한다(`JwtTokenValidator`, auth → common 한 방향). security는 토큰 기술을 모른다.
- 인가 어휘 **`Role`은 authz leaf(common.security)가 소유**한다. 도메인의 회원 분류(`member.MemberRole`)는 그대로 두고, 둘은 JWT의 role 문자열로만 오간다(발급 시 `name()`, 검증 시 `valueOf`). member 도메인은 순수하게 유지되고, 두 enum은 서로를 직접 참조하지 않는다.
- 필터가 스스로 판정하는 실패(토큰 없음·권한 부족)는 `SecurityErrorCode`가 낸다. 코드는 `UNAUTHORIZED`·`FORBIDDEN`이다.
- 토큰 만료·무효 등 "토큰을 검증해야 아는" access token 실패는 JWT 검증기가 원인마다 WARN을 남기고 `SecurityException(SecurityErrorCode.UNAUTHORIZED)`로 port 호출을 넘어 전파한다. 필터가 공통 베이스 `CustomException`으로 받아 세부 사유 없이 `UNAUTHORIZED` 하나로 답한다. 그 밖의 예외는 잡지 않고 전파한다.
- ArchUnit이 "common은 leaf(도메인·auth 무의존)"를 강제한다.
- 클라이언트는 응답 코드로 토큰 만료와 무효를 가를 수 없다. 둘 다 다시 로그인하거나 토큰을 재발급받는다.

## Consequences

- auth가 common.security의 오류 코드를 쓰지만 방향은 auth → common 그대로라 leaf 규칙은 깨지지 않는다.
