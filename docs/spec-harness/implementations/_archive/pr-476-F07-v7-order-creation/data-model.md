# Data Model: F07-v7-order-creation

주문(`Order`)이 주문 경로와 진행 중 자리를 갖고, 진행 중인지·포기할 수 있는지·다시 온 주문 생성이 같은 내용인지를 답한다. 결제(`Payment`)에는 포기로 닫히는 종결 코드 하나가, 장바구니(`CartItem`)에는 결제 완료로 빠지는 전이 하나가 더해진다.

## 용어

가져온 `upstream/glossary.md`와 계약 '식별'·'금액'의 말을 그대로 쓴다. 코드와 이어 주는 것만 적는다.

| 용어 | 코드 | 뜻 |
| --- | --- | --- |
| 승인 직전 쓰기 | `PaymentService.markInProgress` | 결제사에 승인을 요청하기 직전에 주문이 결제할 수 있는지 다시 보고 결제 시도를 확인 중으로 바꾸는 쓰기 |
| 주문 경로 | `OrderSource` (`CART`·`DIRECT`) | 주문을 어디서 시작했는지. 주문 생성에 실려 온 값을 그대로 저장한다 |
| 본 금액 | 요청의 `expectedAmount` (64비트 정수) | 구매자가 주문서에서 본 합계. 저장하지 않는다. 주문이 만들어졌으면 주문 금액과 같다 |
| 주문 금액 | `Order.totalPrice` | 품목마다 단가 × 주문 수량의 합 |
| 만료 시점 | `OrderPaymentDeadline.expiresAt(createdAt)` | 주문을 만든 때 + 결제 기한(60분) |
| 확인 중인 결제 시도 | `PaymentStatus.isPending()` (`IN_PROGRESS`·`UNKNOWN`) | 승인을 불렀고 결과를 기다리거나 모른다 |
| 결제 대기인 시도 | `PaymentStatus.READY` | 결제를 시작했고 승인을 아직 부르지 않았다 |
| 진행 중인 주문 | `Order.isInProgress(...)` | `INIT`이고 결제할 수 없는 주문이 아니다. 만료 시점 전이거나 확인 중인 결제 시도가 있다 |
| 진행 중 자리 | `Order.inProgressMemberId` | 결제 전 주문이 쥐는 회원 번호. 유일 제약으로 회원마다 한 주문만 쥔다 |
| 기존 주문 포기 | `AbandonOrderUseCase` | 회원이 자기 결제 전 주문을 취소해 재고를 바로 돌려받는 요청 |
| 주문 만료 | `ExpireOrderService.expireOrder` | 만료 시점이 지났고 확인 중인 시도가 없는 결제 전 주문을 취소하는 것. 만료 배치와 주문 생성이 부른다 |
| 장바구니 빼기 | `CartItemSubtractor` | 장바구니 주문의 결제 완료로 그 주문 수량만큼 구매자의 장바구니에서 빼는 것 |

## 엔티티

### Order (aggregate root)

```yaml
aggregate:
  name: Order
  root: Order
  purpose: 주문 금액·품목·주문 경로가 만든 뒤 바뀌지 않고, 결제 전 주문은 결제 완료나 취소 하나로만 끝난다
  members:
    - OrderItem — 상품마다 하나. 단가와 주문 수량
    - OrderItemCancellation — 결제 완료 뒤 취소 내역(지금 그대로)
  invariants:
    - 품목은 하나 이상이고 같은 상품이 두 품목이 되지 않는다
    - 단가는 1 이상, 주문 수량은 1~99다
    - 주문 금액은 품목마다 단가 × 주문 수량의 합이고, int 범위 안이다
    - 주문 경로·회원·주문 멱등 키는 만들 때 정해지고 바뀌지 않는다
    - 진행 중 자리는 INIT인 동안만 쥐고, INIT을 떠나는 전이가 비운다
  states: [INIT, PAID, CANCELED]
  transitions:
    - "INIT -> PAID : 결제 완료 확정"
    - "INIT -> CANCELED : 주문 만료, 기존 주문 포기"
    - "PAID -> CANCELED : 모든 품목의 수량이 취소됨(F02, 지금 그대로)"
  references_by_id:
    - Member (memberId)
    - Product (OrderItem.productId)
```

- **만드는 관문** `Order.create(memberId, idempotencyKey, orderSource, lines, expectedAmount)` 하나다. `lines`는 상품 번호·단가·주문 수량이다.
  - 위 불변식을 모두 검사한다. 품목이 비었거나 같은 상품이 두 줄이거나 단가·수량이 범위 밖이면 `IllegalArgumentException`이다. 요청 검사가 먼저 거르므로 코드 결함이다.
  - 합계를 64비트로 더해 int 범위를 넘으면 `ORDER_AMOUNT_OVERFLOW`, 합계가 본 금액과 다르면 `ORDER_AMOUNT_CHANGED`로 거부한다.
  - 진행 중 자리에 회원 번호를 넣는다. 판매 상태와 재고는 이 관문 앞에서 거른다.
- **옛 생성 메서드를 없앤다.** `Order.create(memberId)`·`Order.create(memberId, idempotencyKey)`는 지우고, `addOrderItem`과 `OrderItem.of`는 관문 안에서만 부르고 바깥에서 부를 수 없게 공개 범위를 좁힌다. 동시성 실험 서비스(`OrderCreateConcurrencyService`)와 테스트 픽스처는 새 관문을 쓴다. 이때 주문 경로는 `DIRECT`, 주문 멱등 키는 새 UUID, 본 금액은 계산한 합계를 넘긴다.
- **한 회원에게 결제 전 주문이 둘 이상인 상태는 만들 수 없다.** 어떤 길로 만들든 주문 여럿이 필요한 실험 서비스와 테스트는 주문마다 회원을 나누거나, 앞 주문을 결제 완료나 취소로 내보낸 뒤 다음 주문을 만든다. 자리를 채우지 않고 주문을 만드는 메서드는 두지 않는다.
- **다시 온 주문 생성 비교** `matchesCreateRequest(quantitiesByProductId, expectedAmount, orderSource)`: 상품별 수량 맵, 본 금액과 주문 금액, 주문 경로가 모두 같으면 true. 품목 순서는 보지 않는다.
- **진행 중인지** `isInProgress(now, deadline, hasPendingPayment)`: `INIT`이고 `!isUnpayable(now, deadline, hasPendingPayment)`. 만료 경계는 `isUnpayable` 한 곳에 있다.
- **포기 판정** `decideAbandon(hasPendingPayment)`:
  - `CANCELED`면 "이미 취소"를 돌려준다.
  - `PAID`면 `ORDER_ALREADY_PAID`, 확인 중인 시도가 있으면 `PAYMENT_RESULT_PENDING`으로 던진다.
  - 그 밖이면 "포기 가능"을 돌려주고, 부르는 쪽이 `cancelBeforePayment()`로 `CANCELED`로 만든다.
- **장바구니에서 뺄 주문인지** `removesFromCartOnPayment()`: 주문 경로가 `CART`면 true.
- **자리 비우기**: `completePayment()`와 `cancelBeforePayment()`가 진행 중 자리를 비운다. 서비스는 자리를 직접 바꾸지 않는다.

### Payment

- 종결 코드 `ORDER_ABANDONED`(→ `EXPIRED`)를 더한다. 기존 주문 포기가 결제 대기인 시도를 닫을 때 쓴다. 응답과 결제 상태 조회에서 `EXPIRED`는 중단으로 보인다(지금 그대로).
- 닫을 수 있는지는 지금의 `tryExpire`가 답한다. 결제 대기면 닫고 true, 승인을 부른 뒤면 false.

### CartItem

- 불변식(지금 그대로): 회원과 상품마다 하나이고, 수량은 1~99다.
- `subtractOrdered(quantity)`: 지금 수량이 주문 수량 이하면 바꾸지 않고 "비워진다"를 돌려주고, 부르는 쪽이 행을 지운다. 크면 수량을 주문 수량만큼 줄이고 "남는다"를 돌려준다. 수량이 1보다 작아지는 순간이 없다.

## 관계

- 주문 1 — N 주문 품목(지금 그대로). 주문 1 — N 결제 시도(id 참조, 지금 그대로).
- 장바구니 빼기는 결제 시도의 주문에서 회원 번호와 상품별 주문 수량을 얻어, 그 회원의 그 상품 장바구니 항목만 찾는다.

## 상태 전이 (lifecycle)

### 주문 생성의 판정

계약 '판정 순서'를 이 순서로 본다. 이 표가 판정 순서의 정본이다. 1·2는 HTTP 경계, 3부터는 트랜잭션 안이다.

| 순서 | 조건 | 결과 |
| --- | --- | --- |
| 1 | 로그인하지 않았다 | `UNAUTHORIZED` |
| 2 | 입력 제약을 어겼다 | `INVALID_REQUEST` |
| 3 | 주문 멱등 키가 이 회원의 주문에 묶였다 | 같은 내용이면 그 주문을 지금 상태로 201, 다르면 `ORDER_IDEMPOTENCY_KEY_CONFLICT` |
| 4 | 진행 중 자리를 쥔 이 회원의 주문이 진행 중이다 | `ORDER_IN_PROGRESS`. 진행 중이 아니면 그 주문을 만료 처리하고 다음으로 간다 |
| 5 | 없거나 삭제됐거나 판매 중지인 상품이 있다 | `ORDER_PRODUCT_NOT_ORDERABLE` |
| 6 | 품절 상태이거나, 잠금 없이 읽은 재고가 주문 수량보다 적거나 재고 행이 없는 상품이 있다 | `ORDER_OUT_OF_STOCK` |
| 7 | 합계가 int 범위를 넘는다 | `INTERNAL_ERROR`(원인 `ORDER_AMOUNT_OVERFLOW`) |
| 8 | 본 금액이 합계와 다르다 | `ORDER_AMOUNT_CHANGED` |
| 9 | 그 밖 | 주문을 저장하고 맨 뒤에서 재고를 잠가 줄인다. 그때 모자라면 `ORDER_OUT_OF_STOCK`으로 전부 롤백 |

- 거부되면 4의 만료 처리도 함께 롤백된다.
- 저장이나 만료 처리가 경합에 지면 처음부터 다시 판정한다(`architecture.md` '예외 및 실패 처리').

### 주문 상태

```
INIT ──(결제 완료 확정)──▶ PAID                                  자리 비움
INIT ──(주문 만료: 만료 시점이 지났고 확인 중인 시도가 없다)──▶ CANCELED  자리 비움 + 재고 복구 outbox 이벤트
INIT ──(기존 주문 포기: 확인 중인 시도가 없다)──▶ CANCELED          자리 비움 + 같은 트랜잭션에서 재고 증가
PAID ──(모든 품목 수량 취소, F02)──▶ CANCELED
```

- 주문 만료는 만료 배치와 주문 생성이 같은 메서드로 한다.
- 만료와 포기는 모두 `INIT`에서만 전이한다. 둘이 겹치면 주문 행 잠금으로 하나씩 처리된다. 뒤에 온 쪽은 잠금 뒤 `CANCELED`를 보고 아무것도 바꾸지 않고, 잠금 전에 그 주문을 읽어 둔 쪽만 행 버전 충돌로 져 다시 판정한다. 그래서 재고는 둘 중 하나의 길로 한 번만 돌아온다.
- `CANCELED`인 주문의 포기는 아무것도 바꾸지 않고 `CANCELED`를 돌려준다.

### 결제 시도 (이번에 더하는 것)

```
READY ──(기존 주문 포기)──▶ EXPIRED (ORDER_ABANDONED)
```

### 장바구니 항목 (이번에 더하는 것)

```
수량 q ──(장바구니 빼기 M, q > M)──▶ 수량 q - M
수량 q ──(장바구니 빼기 M, q ≤ M)──▶ 삭제
없음 ──(장바구니 빼기)──▶ 없음
```

## 불변식 (invariants)

- **한 회원의 진행 중인 주문은 많아야 하나다.** 여러 주문에 걸친 정책이고, 진행 중 자리의 유일 제약(`uk_order_in_progress_member`)이 지킨다. 결제 전 주문을 만드는 길은 주문 생성 하나이고, 자리를 쥐지 않은 결제 전 주문은 진행 중이 아니다. 자리를 잃는 길이 만료 처리와 포기뿐이고, 둘 다 주문을 취소하기 때문이다. 마이그레이션 전부터 있던 주문은 `db-schema.md` '마이그레이션 고려사항'을 따른다.
- 주문 멱등 키 하나는 그 회원의 주문 많아야 하나에 묶인다(`uk_order_member_idempotency`, 지금 그대로).
- 주문 금액·단가·수량·주문 경로는 만든 뒤 바뀌지 않는다. 바꾸는 메서드가 없다.
- 결제 시도 하나의 완료로 장바구니에서 빠지는 것은 많아야 한 번이다. 완료 확정(`COMPLETE`)은 시도마다 한 번만 일어나고, 빼기는 그 트랜잭션 안에서만 한다.
- 주문 만료나 포기로 취소된 주문의 재고는 품목마다 주문 수량만큼 한 번만 돌아온다.
