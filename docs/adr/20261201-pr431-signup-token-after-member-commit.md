# 회원가입은 회원 등록을 커밋한 뒤에 토큰을 Redis에 저장한다

- Status: accepted
- Date: 2026-12-01

## Context

회원가입은 회원을 DB에 등록하고 토큰을 발급해 Redis에 저장한다. 둘을 한 트랜잭션으로 묶으면 DB가 커밋되기 전에 토큰이 Redis에 저장되고, 그 뒤 DB가 롤백되면 없는 회원의 토큰이 남는다.

이 ADR은 회원가입 트랜잭션을 `Propagation.NOT_SUPPORTED`로 분리한 결정(→ PR#97)을 대체한다. 트랜잭션을 열지 않는 흐름을 `usecase/`로 옮기고 애너테이션을 없애면서(→ PR#248) `NOT_SUPPORTED`가 없어졌고, 저장 순서는 그대로 지켜진다.

## Decision

회원가입 흐름(`AuthSignUpUseCase.signUp`)에는 트랜잭션을 두지 않는다. 회원 등록(`RegisterMemberService.register`)이 자기 트랜잭션에서 커밋된 뒤에 토큰을 발급해 Redis에 저장한다.

## Consequences

- 커밋되지 않은 회원의 토큰이 Redis에 남지 않는다.
- Redis 저장이 실패하면 회원은 이미 만들어져 있다. 회원은 다시 가입하면 이메일 중복 응답을 받고, 로그인하면 된다.
- 커밋 뒤에 실행되는 이벤트(`@TransactionalEventListener(AFTER_COMMIT)`)로 토큰을 저장하지 않는다. Redis 저장이 실패한 것을 회원에게 답할 수 없어, 토큰 저장이 실패하면 바로 실패시키는 결정과 맞지 않는다.
- 가입 흐름에 `@Transactional`을 붙이면 순서가 깨진다. `usecase/`의 `@Transactional`은 ArchUnit이 막는다.
