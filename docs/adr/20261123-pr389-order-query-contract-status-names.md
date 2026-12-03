# 주문 조회는 결제·환불 상태를 웹과 합의한 이름으로 내보낸다

- Status: superseded by [20261203-pr437-order-query-contract-status-names](20261203-pr437-order-query-contract-status-names.md)
- Date: 2026-11-23

## Context

회원 주문 조회(`GET /orders`, `GET /orders/{orderId}`)는 주문의 마지막 결제 시도 상태와 환불 진행 상태를 응답에 담는다. 서버 안에서는 결제 상태가 일곱(`READY`·`IN_PROGRESS`·`UNKNOWN`·`SUCCEEDED`·`FAILED`·`REJECTED`·`EXPIRED`), 환불 상태가 다섯(`READY`·`IN_PROGRESS`·`UNKNOWN`·`MANUAL_REVIEW`·`SUCCEEDED`)이라 회원에게 보일 값으로 접어야 한다.

웹과 서버는 기능 spec 저장소의 결제·환불 계약에서 이 값을 이미 정해 두었다. 결제는 `READY`·`PENDING`·`SUCCEEDED`·`FAILED`·`REJECTED`·`EXPIRED`, 환불은 `PENDING`·`SUCCEEDED`다. 그런데 이 계약보다 먼저 만든 주문 취소 응답은 환불 상태를 `IN_PROGRESS`·`COMPLETED`로 내보내고, `refundedAmount`를 그 취소 한 건의 금액이라는 뜻으로 쓴다.

## Decision

**주문 조회는 계약의 이름을 쓴다.**

- 결제 상태는 계약의 여섯 값으로 내보낸다. `IN_PROGRESS`와 `UNKNOWN`은 회원이 할 일이 "결과를 기다린다"로 같아 `PENDING` 하나로 접는다. 결제를 시작하지 않은 주문은 값을 비운다(`null`).
- 환불 상태는 `PENDING`·`SUCCEEDED`로 내보낸다. 사람이 처리해야 하는 환불(`MANUAL_REVIEW`)도 회원이 할 일이 없어 `PENDING`이다.
- 이 결제에서 실제로 돌아간 환불 금액의 누계는 `refundSucceededAmount`로 이름을 붙인다. 취소 응답의 `refundedAmount`와 뜻이 달라 같은 이름을 쓰지 않는다.

주문 취소 응답의 이름은 이 결정에서 바꾸지 않는다. 취소를 환불 계약대로 고칠 때 함께 맞춘다.

## Consequences

- 결제 계약대로 결제 상태 조회 API를 만들 때 같은 이름을 쓰므로, 웹은 그때부터 결제 상태를 한 벌의 이름으로 다룬다. 서버가 내부 상태를 더 나눠도 응답은 바뀌지 않는다.
- 취소 응답을 맞추기 전까지 같은 환불이 취소 응답에서는 `COMPLETED`, 주문 조회에서는 `SUCCEEDED`로 나간다. 이 차이는 `docs/api-spec.md`의 주문 상세 절에 적어 두었다. 이것을 불일치로 보고 조회 쪽을 `COMPLETED`로 바꾸면 계약과 어긋난다. 맞출 쪽은 취소 응답이다.
- 취소 응답의 이름을 바꾸는 것은 웹이 받는 값이 바뀌는 변경이라 웹과 함께 배포해야 한다.
