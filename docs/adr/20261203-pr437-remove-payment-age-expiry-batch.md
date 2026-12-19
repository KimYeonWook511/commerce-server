# 결제 대기를 시도의 나이로 끝내는 배치(`ExpirePaymentUseCase`)를 지운다

- Status: superseded by [20261219-pr479-order-deadline-decides-payability](20261219-pr479-order-deadline-decides-payability.md)
- Date: 2026-12-03

## Context

- 주문을 결제할 수 없게 만드는 길은 주문 만료와 기존 주문 포기다. 주문 만료 배치는 만료된 주문의 결제 대기를 같은 트랜잭션에서 끝낸다.
- 결제 시작은 주문 행을 잠그지 않아, 주문 만료와 겹치면 취소된 주문에 결제 대기가 남을 수 있다.

### 검토한 안

- 그 배치를 남기고 조건을 "결제할 수 없는 주문"으로 바꾼다: 만료된 주문은 주문 만료 배치와 같은 일을 해 두 배치가 같은 결제를 두고 겹친다. 남은 결제 대기는 끝내지 않아도 중단으로 보인다.

## Decision

- `ExpirePaymentUseCase`와 그 스케줄을 지운다. 주문 만료 시점은 도메인 정책 `OrderPaymentDeadline` 하나가 정하고, 주문 만료 배치와 결제 쪽 판정이 함께 쓴다.
- 남은 결제 대기는 결제 API와 주문 목록·상세에서 `Payment.visibleState`로 중단으로 보인다.

### 근거

- 같은 일을 하는 배치가 하나면 겹침이 없다.

## Consequences

- 결제 시작과 주문 만료가 겹친 주문에 `READY` 행이 남는다. 그 뒤의 응답과 조회에는 중단으로 보이고 승인 요청은 `ORDER_NOT_PAYABLE`로 막힌다. 그 결제로 승인이 나가 받아들이지 않음과 환불로 끝나는 일은 없다.
