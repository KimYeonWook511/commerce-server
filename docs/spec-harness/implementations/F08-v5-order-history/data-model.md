# Data Model: F08-v5-order-history

엔티티와 상태 전이는 바뀌지 않는다. 주문 내역 구분과 환불 요약은 저장하지 않고 조회할 때 주문 상태와 결제 시도·환불에서 계산한다.

## 용어

가져온 `upstream/glossary.md`와 계약 '상태값'·'금액'의 말을 그대로 쓴다. 코드와 이어 주는 것만 적는다.

| 용어 | 코드 | 뜻 |
| --- | --- | --- |
| 주문 내역 구분 | `OrderHistoryStatus` (`PENDING`·`PAID`·`CANCELED`·`REJECTED`) | 계약 '상태값'의 표를 위에서부터 따져 처음 걸리는 줄. 어느 줄에도 걸리지 않으면 구분이 없고 주문 내역에 보이지 않는다 |
| 확인 중인 결제 시도 | `PaymentStatus.isPending()` (`IN_PROGRESS`·`UNKNOWN`) | 지금과 같다 |
| 보일 만한 결제 시도 | 확인 중 ∪ `SUCCEEDED` ∪ `REJECTED` | 주문 내역 구분이 읽는 세 사실의 합집합. 목록을 나눠 읽을 때 이 시도가 있는 주문만 고른다. 세 사실과 이 집합은 결제 쪽 adapter 한 곳에서 `PaymentStatus`로 만든다 |
| 환불 완료 | `RefundStatus.isCompleted()` (`SUCCEEDED`) | 환불 하나가 F02 계약의 환불 완료인지. 그 밖의 상태(운영자 환불 대상 포함)는 환불 진행 중이다 |
| 환불 요약 | `OrderRefundSummary` | 취소 환불 또는 불성립 환불 중 하나. 금액과, 환불 진행 중인지 환불 완료인지를 담는다. 합칠 환불 행이 하나도 없으면 환불 요약이 없다(응답의 `null`). 하나라도 완료가 아니면 진행 중이다 |
| 취소 환불 | `OrderRefundSummary` | `SUCCEEDED`인 시도의 환불 금액 합(`Payment.refundOpenedAmount`)과 그 시도의 환불 행 |
| 불성립 환불 | `OrderRefundSummary` | `REJECTED`인 시도마다 결제 상태 조회가 돌려줄 금액으로 싣는 값(`Payment.refundOpenedAmount`)의 합과 그 시도들의 환불 행 |
| 지금 시각 | `LocalDateTime.now(clock)` | `Clock` 빈(`ClockConfig`)에서 읽는 시각. 결제 시작·승인 요청·결제 상태 조회가 이미 이것을 쓴다. 테스트는 이 빈을 바꿔 끼워 시각을 옮긴다 |
| 만료 시점 | `OrderPaymentDeadline.expiresAt(createdAt)` | 주문을 만든 때 + 결제 기한(60분) |
| 진행 중인 주문 | `Order.isInProgress(지금 시각, 결제 기한, 확인 중인 시도가 있는지)` | `INIT`이고, 지금 시각이 만료 시점 전이거나 확인 중인 결제 시도가 있다. 결제 시작이 결제할 수 없는 주문으로 거절하는 판정(`Order.isUnpayable`)의 반대다 |
| 주문한 때 | `Order.createdAt` + 서버 기본 시간대 | 응답에는 시간대를 붙인 시각으로 낸다 |
| 품목 순서 | 주문 품목 번호 오름차순 | 주문 생성에 실린 순서. 목록의 첫 품목과 상세의 품목 순서가 모두 이것이다 |

## 엔티티

### Order (aggregate root) — 바뀌지 않음

- 주문 내역 구분 규칙(`OrderHistoryStatus.of`)과 환불 요약 규칙(`OrderRefundSummary.of`)을 order 도메인에 둔다. 둘 다 결제 시도 엔티티가 아니라 결제 쪽 사실만 받는다(ddd `aggregate-refs-by-id`).
  - `OrderHistoryStatus.of`: 주문 상태, 확인 중·`SUCCEEDED`·`REJECTED` 시도가 있는지
  - `OrderRefundSummary.of`: 금액, 합칠 환불 행 수, 완료가 아닌 환불 행이 있는지
- 진행 중인지(`Order.isInProgress`)는 그대로이고, 부르는 쪽이 지금 시각을 `Clock`으로 읽어 넘긴다.

### Payment (aggregate) · Refund (aggregate) — 바뀌지 않음

주문 내역은 읽기만 한다. `RefundStatus`에 `isCompleted()`를 더할 뿐 전이는 그대로다.

## 기대는 불변식

목록을 보일 만한 결제 시도로 고르는 것과 환불 요약의 금액(ADR-L1)이 아래에 기댄다. 지금 코드가 이미 지키고 있고, 이 작업은 바꾸지 않는다.

| 불변식 | 지키는 곳 | 깨지면 |
| --- | --- | --- |
| 1. 주문이 `PAID`면 그 주문에 `SUCCEEDED` 시도가 있다 | `Order.completePayment()`를 부르는 곳은 `PaymentApprovalService.confirm` 하나이고, 같은 트랜잭션에서 시도를 `SUCCEEDED`로 바꾼다 | 그 주문이 목록과 상세 모두에서 로그 없이 보이지 않는다 |
| 2. `SUCCEEDED` 시도가 있으면 주문은 `PAID`나 `CANCELED`다 | 승인은 주문이 `INIT`일 때만 완료되고 그 밖이면 받아들이지 않음이 된다(`ApprovalAcceptance.decide`). `PAID` 주문은 회원의 전부 취소로만 `CANCELED`가 된다 | 그 주문이 목록 한 페이지에서 빠져 페이지가 요청 개수보다 짧아지고, 목록과 상세가 ERROR 로그를 남긴다 |
| 3. 결제 시도의 회원은 그 주문의 회원이다 | 결제 시작이 남의 주문을 거절한다(`StartPaymentUseCase`) | 그 주문이 목록에서 로그 없이 빠진다. 목록은 주문을 읽을 때 회원으로 한 번 더 걸러 남의 주문은 보이지 않는다 |
| 4. `REJECTED` 시도의 환불은 받아들이지 않을 때 연 하나이고, 같은 트랜잭션에서 저장된다 | `Payment.reject`, `PaymentApprovalService.confirm` | 불성립 환불의 금액이나 상태가 결제 상태 조회와 어긋난다 |
| 5. `SUCCEEDED` 시도의 환불은 회원 취소로만 열린다 | `Payment.openRefund`를 부르는 곳은 `CancelPaidOrderService` 하나다 | 취소 환불 금액이 단가 × 취소된 수량의 합과 어긋난다 |
| 6. `refund_opened_amount`는 그 시도의 환불 행 금액 합이다 | `Payment.addRefund`가 환불을 만들며 함께 더한다 | 취소 환불·불성립 환불의 금액이 환불 행과 어긋난다 |

## 상태 전이

해당 없음. 이 작업은 전이를 더하거나 바꾸지 않는다.
