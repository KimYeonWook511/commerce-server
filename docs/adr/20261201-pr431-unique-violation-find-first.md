# 유일 제약 위반은 먼저 찾아 거르고 남은 충돌은 정해진 것만 adapter가 도메인 예외로 바꾼다

- Status: superseded by [20261203-pr437-unique-violation-find-first](20261203-pr437-unique-violation-find-first.md)
- Date: 2026-12-01

## Context

유일 제약에 걸리는 값은 이메일이나 멱등키처럼 정상 흐름에서 겹치는 일이 드물고, 트랜잭션이 짧아 조회와 저장 사이의 틈도 좁다. 그래서 사전 조회로 거르고 남은 충돌은 결함처럼 500으로 드러낸다.

이 ADR은 유일 제약 위반을 find-first로 통일한 결정(→ PR#109)을 대체한다. 바뀐 것은 다음과 같다.

- 결제와 환불에서는 500이 진짜 장애와 구분되지 않고 회원이 다시 요청해도 되는지 알 수 없어, adapter가 정해진 제약 위반을 도메인 예외로 바꾼다(→ PR#226, PR#305). 환불의 유일 제약 번역을 정한 ADR(→ PR#305)은 결제 시작을 유스케이스가 직접 받는다고 적었지만, 코드는 결제 시작도 adapter가 바꾼다.
- 결제 모델이 바뀌며 승인은 행을 새로 저장하지 않고, 승인·취소 이력을 따로 저장하던 두 곳이 결제 행과 환불 행으로 옮겨 갔다(→ PR#305).
- application이 `org.springframework.dao`에 의존하지 않는다는 규칙은 구현에 묶이지 않은 DAO 추상 예외를 허용하는 것으로 바뀌었다(→ PR#281).

## Decision

회원 가입, 주문 생성, 장바구니 담기, 재고 복구 메시지 소비는 `DB find → 없으면 insert → 충돌 시 500` 본질 흐름으로 통일한다. 재고 복구 메시지 소비는 HTTP 요청이 아니라서 500 대신 예외를 그대로 전파한다.

결제 시작과 환불 생성도 먼저 찾지만, 남은 충돌 중 정해진 유일 제약 위반만 persistence adapter가 도메인 예외로 바꿔 409로 답하게 한다. 그 밖의 위반은 그대로 올려 보낸다. application은 무결성 위반(`DataIntegrityViolationException`과 그 하위 타입)을 잡지 않는다.

`GlobalExceptionHandler` 에 `DataAccessException` 부모 핸들러(`COMMON-500-2`) 를 추가해 DAO 카테고리 fallback 을 stack trace 와 함께 500 으로 처리한다.

주문 생성에서 정당한 멱등 재요청은 Redis reserve 성공 후 DB find 사전 체크로 흡수하고 race window 충돌은 안전망 500 으로 위임한다. Redis를 쓸 수 없으면 선점 없이 DB find부터 한다(→ PR#180).

## Consequences

- 정상적인 중복과 멱등 재요청은 사전 조회가 거르고, 거르지 못한 결함은 500으로 드러난다.
- 이 방식은 트랜잭션이 짧고 충돌이 드물다는 전제에 기댄다. 어느 곳에서 충돌이 잦아지면 저장한 뒤 예외를 잡는 방식으로 바꿀지 다시 본다.
- 새 유일 제약도 이 두 조건으로 방식을 고른다. 캐시가 빈 뒤 몰리는 삽입이나 대규모 일괄 처리처럼 충돌이 잦으면 저장한 뒤 예외를 잡는 방식이 맞다.
- adapter의 판정은 제약 이름에 기댄다. 마이그레이션에서 이름을 바꾸면 adapter도 함께 고쳐야 한다.
- application이 무결성 위반을 잡지 않는 것은 ArchUnit(`integrityViolationIsTranslatedInAdapter`)이 막는다.
