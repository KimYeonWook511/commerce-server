# Data Model: F07-v7-order-amount-64bit

> 이 문서는 **도메인(개념) 계층**이다 — 무엇이 존재하고, 어떻게 식별되고, 어떻게 상태가 전이되는가.
> 물리 스키마(테이블·컬럼·인덱스·마이그레이션)는 `db-schema.md`가 다룬다.
>
> `plan.md`의 하위 문서다.

---

## 엔티티

엔티티·식별·관계·Aggregate 경계는 바뀌지 않는다. 주문(`Order`, 주문 품목 포함), 결제(`Payment`), 환불(`Refund`)은 각자의 Aggregate이고 서로 ID로 가리킨다. 바뀌는 것은 금액 속성의 범위다.

## 용어

`upstream/glossary.md`와 `upstream/contract.md` '금액'을 따른다. 새 용어는 없다.

## 금액의 범위

### 넓히는 금액 (`long`)

단가에 수량을 곱하거나 상품 종류 수만큼 더한 금액과, 거기서 이어지는 금액이다. 상품 종류 수에는 상한이 없다(`upstream/contract.md` '입력 제약' "주문할 상품 목록 | 필수, 1개 이상"). 상품 가격은 서버가 `int` 상한까지 받는다(`Product.validatePrice`는 0 이하만 막는다).

| 금액 | 어디에 있나 | 왜 넘을 수 있나 |
| --- | --- | --- |
| 품목 하나의 금액(단가 × 수량) | 주문 품목을 더하는 자리, `OrderItem`의 취소 금액 계산, 장바구니 줄 금액(`CartItemResult.lineAmount`) | 단가가 `int` 상한까지 올 수 있어 수량을 곱하면 넘는다 |
| 주문 금액 | `Order.totalPrice`, 주문 생성·진행 중인 주문·주문 내역 목록·상세 응답 | 품목 금액을 종류 수만큼 더한다 |
| 주문 취소 금액 | `Order`의 취소 계획 합산, `OrderCancelPlan.cancelAmount` | 고른 품목의 금액을 더한다 |
| 결제 금액 | `Payment.amount`, 결제 시작·승인 흐름의 금액 인자, 결제 시작 응답(`PaymentView.amount`), 결제사 승인 요청 본문 | 주문 금액이다 |
| 결제창 금액 | 승인 요청 본문(`ApprovePaymentRequest.amount`), 승인 흐름의 인자 | 결제 금액과 비교한다 |
| 결제사가 승인한 금액 | `Payment.approvedAmount`, `PgApproval`, `PgPaymentSnapshot`, `PgLookupAnswer`, 승인 응답 | 결제 금액이다 |
| 누적 환불액·돌려준 금액·남은 금액 | `Payment.refundOpenedAmount`·`refundSucceededAmount`·`remainingRefundableAmount()` | 승인 금액 안에서 쌓이고 빠진다 |
| 환불 금액 | `Refund.amount`, 환불 재확인 판정(`RefundRecheckPolicy`), 운영자 환불 목록 행, 결제 상태와 승인 응답의 환불 금액(`VisibleState.refundAmount`, `PaymentView.refundAmount`) | 여러 품목의 취소 금액이거나 승인 금액 전체다 |
| 취소 응답의 돌려준 금액·남은 금액 | `OrderCancelResult`, `CancelPaidOrderResult` | 환불 금액과 남은 금액이다 |
| 장바구니 합계 | `CartResult.totalAmount` | 줄 금액을 종류 수만큼 더한다 |

### 두는 금액 (`int`)

상품 가격과 주문 품목 단가는 곱하거나 더하지 않고 저장한 값 그대로라 `int`를 넘지 않는다. 단가는 주문할 때의 상품 가격이다(`upstream/contract.md` '금액' "**단가**: 주문을 만들 때의 상품 가격이다.").

### 이미 `long`인 금액

주문 생성의 본 금액, 결제사 취소 요청·응답의 금액과 잔액, 결제사에 보내는 잔액 확인 값(`PgCancelRequest.refundableAmount`), 주문 내역의 환불 요약 금액, 운영자 환불 결과의 돌려준 금액은 이미 `long`이라 바뀌지 않는다.

## 금액을 다루는 규칙

- 단가 × 수량은 `long`으로 곱하고, 품목 금액을 더하는 자리는 `long`으로 더한다. 금액에 `int` 곱셈·덧셈을 쓰지 않는다.
- 지금 `int`인 금액은 `long`, 지금 `Integer`인 금액은 `Long`으로 바꾸고 null의 뜻은 그대로 둔다. 두 `Long`을 `==`·`!=`로 비교하지 않는다. 한쪽을 `long`으로 두거나 `equals`로 비교한다.
- `long` 합계의 넘침은 막지 않는다. 한 주문의 품목은 있는 상품마다 하나뿐이라(F07 판정 순서 5 "없거나 삭제됐거나 판매 중지인 상품이 있다"), `long`이 넘치려면 상품이 4,300만 종류 넘게 있어야 한다(`long` 상한 ÷ 품목 하나의 최대 금액, `int` 상한 × 99).
- 결제사 응답의 금액(`totalAmount`)은 64비트 정수로 읽는다. 64비트 정수가 아니면 지금처럼 금액을 모르는 것으로 본다.
- 주문 생성의 넘침 거부(`ORDER_AMOUNT_OVERFLOW`)를 없앤다. 본 금액과 비교하는 합계가 곧 저장되는 주문 금액이다. 따로 계산한 두 값을 두지 않는다.

## 상태 전이 (lifecycle)

바뀌지 않는다. 금액 비교(본 금액과 합계, 결제창 금액과 주문 금액, 승인 금액과 주문 금액, 환불 금액과 남은 금액, 결제사 취소 금액과 환불 금액)가 정하는 전이는 같고, 비교하는 값의 범위만 넓어진다.
