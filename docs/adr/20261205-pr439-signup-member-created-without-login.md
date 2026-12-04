# 가입에서 회원이 커밋된 뒤 로그인을 만들지 못하면 `MEMBER_CREATED_WITHOUT_LOGIN`으로 답한다

- Status: accepted
- Date: 2026-12-05

## Context

가입은 회원 등록을 커밋한 뒤에 로그인을 Redis에 만든다(→ PR#431). 커밋 뒤 Redis 저장이 실패하면 회원은 생겼는데 일반 장애 응답(503)으로 답해, 웹은 가입됐는지 알 수 없었다. 기능 spec은 이 경우를 `MEMBER_CREATED_WITHOUT_LOGIN`(500)으로 답하게 한다. 회원 등록과 로그인 만들기를 한 트랜잭션처럼 묶는 안은 DB 트랜잭션이 Redis를 되돌리지 못해 택하지 않았다.

## Decision

- 가입 흐름에는 트랜잭션을 두지 않고, 회원 등록이 자기 트랜잭션에서 커밋된 뒤 같은 요청 안에서 로그인을 만든다.
- 커밋이 돌아온 뒤의 실패는 토큰 발급 실패와 로그인 저장소 장애를 포함해 `MEMBER_CREATED_WITHOUT_LOGIN`(500)이고 쿠키를 싣지 않는다. 토큰을 먼저 발급하고 로그인 저장을 마지막에 해, 발급이 실패하면 Redis에 남는 것이 없다.
- 등록이 예외로 끝나 커밋됐는지 모르면 `INTERNAL_ERROR`다.
- 커밋 뒤에 실행되는 이벤트(`@TransactionalEventListener(AFTER_COMMIT)`)로 로그인을 만들지 않는다. 그 실패를 가입 응답에 실을 수 없다.

## Consequences

- 회원이 생긴 것이 확실할 때만 그 응답을 보내, 웹이 "로그인하라"고 안내할 수 있다.
- 커밋되지 않은 회원의 로그인은 Redis에 남지 않는다.
- 가입 흐름에 `@Transactional`을 붙이면 순서가 깨진다. `usecase/`의 `@Transactional`은 ArchUnit이 막는다.
- 이 경로는 adapter WARN과 예외 처리기 ERROR가 함께 남는다(`docs/conventions/logging.md` "처리 위치").
