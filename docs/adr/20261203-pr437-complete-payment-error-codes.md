# Order.completePayment는 INIT이 아닐 때 상태별 errorCode로 거부한다

- Status: accepted
- Date: 2026-12-03

## Context

PR#262의 "order.completePayment 거부 사유를 errorCode로 세분화해 주문 상태 재조회 분기를 제거한다"를 대체한다. 그 결정에서 승인 확정 facade는 이 errorCode로 반려할지 골랐다. 이번 작업에서 받아들일지는 결제 쪽이 잠근 주문에서 읽은 값으로 먼저 판정하게 됐다(같은 작업의 결정 "드러난 승인은 받아들일 수 있는 승인 판정 하나로 처리하고, 두 시도에 걸친 확정은 한 트랜잭션으로 한다").

## Decision

- `Order.completePayment()`가 INIT이 아닐 때 단일 `ORDER_PAID_NOT_ALLOWED` 대신 상태별 errorCode를 던진다(`ORDER_ALREADY_PAID`/`ORDER_CANCELED_FOR_PAYMENT`/`ORDER_INVALID_STATE_FOR_PAYMENT`).
- 승인 확정은 이 errorCode로 받아들일지 고르지 않는다. `ApprovalAcceptance`가 잠근 주문이 결제 전인지 보고 완료로 판정한 뒤에만 `completePayment`를 부르므로, 여기서 거부가 나오면 코드 결함이다.

## Consequences

- 주문 쪽 errorCode가 바뀌어도 승인 확정의 판정은 바뀌지 않는다.
