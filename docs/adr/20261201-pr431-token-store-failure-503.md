# 인증 토큰의 Redis 저장·조회가 실패하면 즉시 503으로 실패시킨다

- Status: superseded by [20261205-pr439-login-store-unavailable-503](20261205-pr439-login-store-unavailable-503.md)
- Date: 2026-12-01

## Context

refresh token은 Redis가 저장소 자체다. 저장에 실패했는데 로그만 남기고 발급하면, 회원은 access token이 만료된 뒤 재발급에서 예상하지 못한 실패를 만난다. 바로 실패시키는 편이 낫다.

이 ADR은 인증 토큰 Redis 저장 실패를 즉시 실패시키는 결정(→ PR#97)을 대체한다. 그 결정은 `AuthException(INTERNAL_ERROR)`로 500을 답했는데, Redis의 일시 장애는 다시 시도할 수 있는 상황이라 503으로 바뀌었다(→ PR#288).

## Decision

Redis 저장/조회가 실패하면 삼키지 않고 `AuthException(REFRESH_STORE_UNAVAILABLE)`(503)을 던진다. Redis 장애 시 신규 로그인/회원가입이 일시적으로 불가하다.

## Consequences

- 재발급도 Redis 장애 동안 실패한다. 유효한 access token을 가진 회원은 영향받지 않는다.
- Redis가 단일 장애점이다. Sentinel이나 Cluster 구성은 아직 하지 않았다.
