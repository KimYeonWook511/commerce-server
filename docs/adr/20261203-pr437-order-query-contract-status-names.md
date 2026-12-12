# 주문 조회는 결제·환불 상태를 웹과 합의한 이름으로 내보낸다

- Status: superseded by [20261212-pr454-member-cancel-sends-after-commit](20261212-pr454-member-cancel-sends-after-commit.md)
- Date: 2026-12-03
- 대체 설명: 주문 취소 응답의 환불 상태도 계약의 이름으로 바꿨다.

## Context

PR#389의 같은 제목 결정을 대체한다. 그 결정은 결제를 시작한 주문의 결제 상태를 마지막 시도의 상태만으로 접었다. 이번 작업에서 주문을 결제할 수 없게 된 뒤 남은 결제 대기를 중단으로 보이게 했다(같은 작업의 결정 "결제 대기를 시도의 나이로 끝내는 배치(`ExpirePaymentUseCase`)를 지운다").

## Decision

- **주문 조회는 계약의 이름을 쓴다.**
- 결제 상태는 계약의 여섯 값으로 내보낸다. `IN_PROGRESS`와 `UNKNOWN`은 회원이 할 일이 "결과를 기다린다"로 같아 `PENDING` 하나로 접는다. 마지막 시도가 `READY`인데 주문이 취소됐거나 결제 기한이 지났으면 `EXPIRED`로 내보낸다(`Payment.visibleState`).
- 결제를 시작하지 않은 주문은 값을 비운다(`null`).
- 환불 상태는 `PENDING`·`SUCCEEDED`로 내보낸다. 사람이 처리해야 하는 환불(`MANUAL_REVIEW`)도 회원이 할 일이 없어 `PENDING`이다.
- 이 결제에서 실제로 돌아간 환불 금액의 누계는 `refundSucceededAmount`로 이름을 붙인다. 취소 응답의 `refundedAmount`와 뜻이 달라 같은 이름을 쓰지 않는다.
- 주문 취소 응답의 이름은 이 결정에서 바꾸지 않는다. 취소를 환불 계약대로 고칠 때 함께 맞춘다.

## Consequences

- 취소 응답을 맞추기 전까지 같은 환불이 취소 응답에서는 `COMPLETED`, 주문 조회에서는 `SUCCEEDED`로 나간다. 이 차이는 `docs/api-spec.md`의 주문 상세 절에 적어 두었다. 이것을 불일치로 보고 조회 쪽을 `COMPLETED`로 바꾸면 계약과 어긋난다. 맞출 쪽은 취소 응답이다.
- 취소 응답의 이름을 바꾸는 것은 웹이 받는 값이 바뀌는 변경이라 웹과 함께 배포해야 한다.
