# 인증/인가 진입점은 common.security leaf가 소유하고, 토큰 인증만 port로 역전한다

- Status: superseded by [20261205-pr439-access-token-failure-security-exception](20261205-pr439-access-token-failure-security-exception.md)
- Date: 2026-12-03

## Context

PR#287의 같은 제목 결정을 대체한다. 그 결정에서 필터는 인증/인가 문제 공간의 코드(`AUTH-401`·`AUTH-403`)를 내보내고, 토큰 만료·무효 같은 세부 코드도 그대로 내보냈다. 이번 작업에서 공통 오류 코드를 계약 이름으로 통일해, 필터는 `UNAUTHORIZED`·`FORBIDDEN`으로 답하고 세부 사유를 응답에 싣지 않는다.

## Decision

- security 전체를 `com.commerce.common.security`로 옮겨 **leaf**로 둔다. 인증/인가를 웹 진입점에 강제하는 authz shared kernel이며, 자기 웹 구성을 스스로 등록하고, 어떤 도메인·auth·토큰 기술(JWT)도 의존하지 않는다.
- "토큰 → 누구인가"라는 **단 하나의 호출만 port로 역전**한다. `TokenValidator`(port, common.security)를 auth가 JWT로 구현한다(`JwtTokenValidator`, auth → common 한 방향). security는 토큰 기술을 모른다.
- 인가 어휘 **`Role`은 authz leaf(common.security)가 소유**한다. 도메인의 회원 분류(`member.MemberRole`)는 그대로 두고, 둘은 JWT의 role 문자열로만 오간다(발급 시 `name()`, 검증 시 `valueOf`). member 도메인은 순수하게 유지되고, 두 enum은 서로를 직접 참조하지 않는다.
- 필터가 스스로 판정하는 실패(토큰 없음·권한 부족)는 `SecurityErrorCode`가 낸다. 코드는 `UNAUTHORIZED`·`FORBIDDEN`이다.
- 토큰 만료·무효 등 "토큰을 검증해야 아는" 실패는 auth의 `AuthException`이 port 호출로 전파되고, 필터가 공통 베이스 `CustomException`으로 받아 세부 사유 없이 `UNAUTHORIZED` 하나로 답한다. 그 밖의 예외는 잡지 않고 전파한다.
- ArchUnit이 "common은 leaf(도메인·auth 무의존)"를 강제한다.

## Consequences

- 클라이언트는 응답 코드로 토큰 만료와 무효를 가를 수 없다. 둘 다 다시 로그인하거나 토큰을 재발급받는다.
