# PAID 주문 취소의 환불 의도를 주문 취소와 단일 tx로 영속화한다

- Status: superseded by [20261212-pr454-member-cancel-sends-after-commit](20261212-pr454-member-cancel-sends-after-commit.md)
- Date: 2026-12-03
- 대체 설명: 커밋 뒤 그 흐름에서 환불을 토스로 바로 보낸다.

## Context

PR#258의 같은 제목 결정을 대체한다. 그 결정은 커밋 뒤 tx 밖에서 결제사 환불을 바로 불렀다. 이번 작업에서 환불은 접수만 하고 결제사로 보내는 코드를 지웠다(같은 작업의 결정 "환불은 접수만 하고 결제사로 보내는 코드를 지운다").

## Decision

- 사용자가 PAID 주문을 취소하면, 조율 service가 한 RDB tx 안에서 `READY 환불(환불 의도) 영속화 + order.cancel() + 재고 복구`를 함께 커밋한다.
- 커밋 뒤 결제사 환불을 부르지 않는다. 환불은 `READY`로 남는다.

## Consequences

- 접수된 환불은 결제사로 보낼 때까지 돈이 돌아가지 않는다. 접수 뒤 1시간이 넘은 `READY` 환불은 환불 통지가 운영자에게 알린다.
