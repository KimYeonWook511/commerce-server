# Architecture: F07-v7-order-creation

> 이 문서는 `plan.md`가 정한 구조 결정을 **구조·레이어·데이터 흐름 수준으로 구체화**한 하위 문서다.
> 총괄 설계·기술 맥락·어떤 설계 문서를 만들지는 `plan.md`를 본다.
>
> 시스템의 현재 진실은 루트 `docs/architecture.md`이며, Root Sync 단계에서 그쪽을 현재 상태로 갱신한다(이번에 안 바뀐 부분은 보존).

---

## 개요

주문 생성은 주문 테이블의 진행 중 자리를 유일 제약으로 잡아 회원마다 진행 중인 주문 하나를 지키고, 경합에 진 요청은 처음부터 다시 판정한다. 포기는 만료와 같은 주문·결제·재고 경계를 같은 트랜잭션에서 처리한다. 장바구니 빼기는 결제 완료 트랜잭션 안에서 구매자의 장바구니 항목을 잠가 뺀다.

## 변경 대상

| 모듈 | 무엇 | 바뀜 |
| --- | --- | --- |
| order | `OrderController` | `POST /orders`에 본 금액·주문 경로. `GET /orders/in-progress`, `POST /orders/{orderId}/abandon` 더함. 계약 '입력 제약'을 어긴 요청은 모두 `INVALID_REQUEST`다: 본문 값, `Idempotency-Key`가 없거나 1~64자가 아님, 포기 경로의 주문 번호가 양의 정수가 아님 |
| order | `OrderCreateRequest`·`OrderCreateItemRequest` | `expectedAmount`(64비트, `IntegerTokenDeserializers.ForLong`)·`orderSource` 더함. 수량 1~99, 같은 상품 두 줄 거부, 정수 토큰만 받음 |
| order | `CreateOrderUseCase` | Redis 선점을 지우고, 경합에 지면 `ContentionRetry`로 `CreateOrderService`를 처음부터 다시 부른다 |
| order | `CreateOrderService` | 판정 순서(`data-model.md` '주문 생성의 판정')대로 보고 저장한 뒤 재고를 차감한다. 자리를 쥔 옛 주문이 진행 중이 아니면 `ExpireOrderService.expireOrder`를 부른다. 장바구니를 비우지 않는다 |
| order | `ExpireOrderService` | `expireOrder`가 주문 행을 `FOR UPDATE`로 읽은 뒤 결제를 닫고(주문 → 결제 순), 만료했는지를 돌려준다. 만료 배치와 주문 생성이 함께 쓴다 |
| order | `OrderQueryService` | 진행 중인 주문 조회 더함 |
| order | `AbandonOrderUseCase`(새)·`AbandonOrderService`(새) | 포기. usecase가 경합을 다시 판정하고, service가 주문·결제·재고를 한 트랜잭션에서 바꾼다 |
| order | `Order`·`OrderSource`(새)·`OrderErrorCode` | 주문 경로, 진행 중 자리, 만드는 관문, 판정 메서드, 계약 이름의 오류 코드 |
| order | `DuplicateOrderAttemptException`(새) | 주문 테이블의 유일 제약 위반. `order/domain/exception/`에 두고 `RuntimeException`을 직접 상속하며 `CreateOrderUseCase`가 언제나 잡는다 |
| order | `PendingPaymentReader`(새 port) | 주문 id들 중 확인 중인 결제 시도가 있는 것과 그 결제 번호 |
| order | `OrderIdempotencyStore`·`RedisOrderIdempotencyStore`·`OrderIdempotencyStoreUnavailableException`·`CartItemRemover` | 지움 |
| order | `OrderRepository`·persistence adapter | 진행 중 자리로 주문 조회 더함. 저장 때 `uk_order_in_progress_member`·`uk_order_member_idempotency` 위반을 `DuplicateOrderAttemptException`으로 옮긴다. `saveChecked`를 더한다: `saveAndFlush`로 저장하고 행 버전 충돌을 `ORDER_CONCURRENTLY_MODIFIED`로 옮긴다. 자리를 비운 주문은 이 메서드로 저장해, 충돌을 그 호출에서 확정하고 자리 비우기를 뒤 쓰기보다 먼저 DB에 쓴다 |
| product | `Product` | `isOrderable()`(삭제되지 않았고 판매 중지가 아님), `isSoldOut()` 더함 |
| payment | `PaymentApprovalService.confirm` | `COMPLETE`이고 주문이 장바구니에서 뺄 주문이면 같은 트랜잭션에서 `CartItemSubtractor`를 부른다 |
| payment | `PaymentService.markInProgress` | 승인 직전 쓰기가 주문 행을 `FOR UPDATE`로 읽은 뒤 결제할 수 있는지 판정한다. 같은 주문의 포기·만료 처리가 커밋되기를 기다려 취소를 보면 `ORDER_NOT_PAYABLE`이고 결제사를 부르지 않는다 |
| payment | `CartItemSubtractor`(새 port) | 회원과 상품별 주문 수량을 받아 장바구니에서 뺀다 |
| payment | `PaymentCloseCode` | `ORDER_ABANDONED` 더함 |
| payment | `PendingPaymentReaderAdapter`(새) | `PendingPaymentReader` 구현 |
| cart | `CartItemSubtractorAdapter`(새)·`CartItem.subtractOrdered` | 구매자의 그 상품 장바구니 항목만 상품 번호 순으로 `FOR UPDATE`로 잠가, 비워지면 지우고 아니면 줄인다 |
| cart | `RemoveCartItemUseCase`(새) | 장바구니 삭제가 낙관 락에 지면 `ContentionRetry`로 다시 시도한다 |
| cart | `CartItemRemoverAdapter` | 지움 |
| 설정 | `order.idempotency.ttl-seconds` | 설정 파일에는 없고 `CreateOrderUseCase`의 `@Value` 기본값으로만 읽는다. 이 `@Value` 읽기와 함께 지운다 |

## 설계 방향

- **회원마다 진행 중인 주문 하나는 진행 중 자리의 유일 제약이 지킨다.** 주문은 만들어질 때 `in_progress_member_id`에 회원 번호를 넣고, 결제 전을 떠나는 전이(결제 완료, 결제 전 취소)에서 비운다. 회원 행을 잠그지 않고 주문 행은 자리를 쥔 자기 옛 주문을 만료 처리할 때만 잠가, 처음 주문하는 회원끼리는 서로 기다리지 않는다. 자리를 비운 뒤에도 옛 값의 유일 인덱스 항목이 DB가 정리하기 전까지 남아, 그동안에는 유일 키 중복 검사가 인덱스에서 이웃한 다른 회원의 자리 항목까지 잠근다. 그래서 그 회원의 자리 비우기가 잠깐 기다릴 수 있다.
- **자리를 비우는 쓰기는 다음 잠금이나 INSERT보다 먼저 DB에 쓴다(flush).** 주문 생성은 옛 주문의 만료 처리를 DB에 쓴 뒤 새 주문을 저장한다. 그러지 않으면 커밋 전까지 남은 옛 자리와 새 주문이 유일 제약에서 부딪힌다. 포기는 자리를 비우는 쓰기를 재고 잠금보다 먼저 DB에 써서, 모든 흐름이 주문(자리) → 재고 순으로 잠근다.
- **결제 전 주문을 바꾸거나 결제사를 부르기 직전인 흐름은 주문 행을 비관적 락(`FOR UPDATE`)으로 먼저 잡는다.** 포기, 주문 만료(배치와 주문 생성), 승인 직전 쓰기, 승인 확정이 모두 주문 → 결제 순으로 잡아 같은 주문에서 하나씩 처리된다. 승인 직전 쓰기는 포기·만료가 커밋되기를 기다린 뒤 취소를 보고 결제사를 부르지 않는다. 포기가 결제 시도를 읽은 뒤 새로 생긴 시도의 승인 직전 쓰기도 취소를 보고 결제사를 부르지 않는다.
- **자리를 쥔 옛 주문이 진행 중이 아니면 주문 생성이 만료 처리한다.** 만료 시점이 지났고 확인 중인 시도가 없는데 아직 만료 배치가 돌지 않은 주문이다. 배치와 같은 `expireOrder`로 결제 대기 시도를 닫고 주문을 취소해 자리를 비우며 재고 복구 outbox 이벤트를 남긴다. 주문 생성이 뒤에서 거부되면 이 만료도 함께 롤백된다.
- **경합은 유일 제약과 행 버전이 하나로 정한다.** 다음 경우에 진 쪽은 롤백하고 처음부터 다시 판정한다.
  - 같은 회원의 동시 주문 생성: 진행 중 자리나 주문 멱등 키의 유일 제약
  - 주문 생성의 만료 처리와 승인 직전 쓰기·만료 배치·포기: 주문 행 비관적 락으로 하나씩 처리되고, 잠금 전에 읽은 값으로 판정했으면 결제·주문 행 버전에서 걸린다
  - 포기와 결제 시작: 결제 시작은 주문 행을 잠그지 않아 둘 다 커밋될 수 있고, 남은 결제 대기 시도는 그 승인 직전 쓰기가 주문 행 잠금에서 취소를 보고 거부한다

  다시 판정할 때는 이긴 쪽이 커밋한 상태를 읽는다.
- **재고는 지금처럼 맨 뒤에 상품 번호 순으로 잠근다.** 포기의 재고 증가도 상품 번호 순이다. 주문 생성의 만료 처리는 재고를 잠그지 않고 outbox 이벤트만 남긴다.
- **포기는 만료와 같은 경계다.** 결제를 port 없이 다루고, 결제 대기인 시도를 `ORDER_ABANDONED`로 닫은 뒤 주문을 취소한다. 재고는 outbox가 아니라 같은 트랜잭션 맨 뒤에서 늘린다. 계약이 포기로 취소로 보일 때 재고가 이미 돌아와 있다고 정하기 때문이다.
- **장바구니 빼기는 결제 완료와 한 트랜잭션이다.** 결제 완료는 주문 → 결제 → 장바구니 항목 순으로 잠근다. 회원의 장바구니 변경은 장바구니 항목만 낙관 락으로 바꾸므로 순서가 거꾸로 되는 흐름이 없다. 겹치면 회원의 변경이 지고 다시 시도한다. 빼기가 DB 오류로 실패하면 결제 완료 확정도 커밋되지 않아 시도가 확인 중으로 남는다. 결제사의 결제는 완료된 상태라 대사가 완료로 확정한다.

## 데이터 흐름

**주문 생성**

```
POST /orders
 → OrderController: 헤더·경로·본문 검사 (INVALID_REQUEST)
 → CreateOrderUseCase (트랜잭션 밖, 경합에 지면 다시 판정)
 → CreateOrderService (트랜잭션): data-model.md '주문 생성의 판정' 3번부터 끝까지
    · 진행 중 판정: 진행 중 자리로 옛 주문 조회 → PendingPaymentReader → isInProgress면 ORDER_IN_PROGRESS,
      아니면 ExpireOrderService.expireOrder(옛 주문) → saveChecked(옛 주문)(DB에 씀, 옛 자리 비움)
    · 저장: Order.create(…) 저장 → 상품 번호 순 재고 차감(FOR UPDATE) → 커밋
 → 201 { orderId, totalPrice, status }
```

**진행 중인 주문 조회**

```
GET /orders/in-progress → OrderQueryService (읽기 트랜잭션)
  진행 중 자리로 회원의 주문 조회 → PendingPaymentReader → isInProgress면
  → 품목(단가·수량), 상품 이름(ProductNameReader), 확인 중이면 결제 번호
  → 200 { order: … | null }
```

**기존 주문 포기**

```
POST /orders/{orderId}/abandon → AbandonOrderUseCase (트랜잭션 밖, 경합에 지면 다시 판정)
 → AbandonOrderService (트랜잭션)
    1. 주문 행 FOR UPDATE. 없거나 남의 것 → ORDER_NOT_FOUND
    2. 활성 결제 시도 조회 → Order.decideAbandon (CANCELED → 그대로 돌려줌, PAID → ORDER_ALREADY_PAID, 확인 중 → PAYMENT_RESULT_PENDING)
    3. 결제 대기 시도가 있으면 tryExpire(ORDER_ABANDONED) → saveChecked
    4. cancelBeforePayment(자리 비움) → saveChecked(DB에 씀) → 상품 번호 순 재고 증가
 → 200 { orderId, CANCELED }
```

**장바구니 빼기**

```
PaymentApprovalService.confirm (트랜잭션, 주문 행 FOR UPDATE)
  COMPLETE → order.completePayment(자리 비움)
  order.removesFromCartOnPayment() → CartItemSubtractor.subtract(memberId, 상품별 주문 수량)
    → CartItemSubtractorAdapter: (회원, 상품) 항목을 상품 번호 순 FOR UPDATE
       → subtractOrdered가 비워진다고 하면 삭제, 아니면 줄임. 항목이 없으면 건너뜀
```

## 예외 및 실패 처리

| 상황 | 결과 |
| --- | --- |
| 재고 차감에서 모자람(잠금 없는 확인 뒤 다른 주문이 가져감) | `ORDER_OUT_OF_STOCK`, 주문 저장과 옛 주문의 만료 처리까지 롤백. 주문 멱등 키는 묶이지 않는다 |
| 합계 넘침 | `ORDER_AMOUNT_OVERFLOW`(분류 `INTERNAL`, 코드 `INTERNAL_ERROR`). 아무것도 저장되지 않는다 |
| 주문 생성이 경합에 짐: 진행 중 자리·주문 멱등 키의 유일 제약 위반(`DuplicateOrderAttemptException`), 만료 처리의 결제 행 충돌(`expireOrder`가 결제를 저장할 때 예외를 바꾸지 않아 Spring의 `OptimisticLockingFailureException`이 그대로 올라온다), 옛 주문 `saveChecked`의 `ORDER_CONCURRENTLY_MODIFIED`, 판정 뒤 바뀌어 `expireOrder`가 만료하지 않은 옛 주문(`ORDER_CONCURRENTLY_MODIFIED`) | usecase가 트랜잭션 밖에서 `ContentionRetry`로 처음부터 다시 판정한다(최대 세 번, 사이 10~50ms). 다시 판정하면 같은 키는 이긴 주문을 받고, 다른 키나 승인 직전 쓰기가 이긴 경우는 `ORDER_IN_PROGRESS`를 받는다. 세 번 다 지면 `INTERNAL_ERROR`이고 아무것도 바뀌지 않는다 |
| 포기가 경합에 짐: 결제 시도 `saveChecked`의 `PAYMENT_CONCURRENTLY_MODIFIED`, 주문 `saveChecked`의 `ORDER_CONCURRENTLY_MODIFIED`(그사이 승인 직전 쓰기, 결제 시작, 주문 만료, 주문 생성의 만료 처리) | 위와 같이 다시 판정한다. 다시 읽은 결과로 `PAYMENT_RESULT_PENDING`·`CANCELED`를 받거나 새 결제 대기 시도를 닫고 취소한다 |
| 재고 잠금 대기 시간 초과·데드락 | `INTERNAL_ERROR`, 롤백. 다시 판정하지 않는다. 같은 키로 다시 보내면 처음부터 판정한다 |
| 포기·주문 생성의 만료 처리와 만료 배치가 겹침 | 주문 행 잠금으로 하나씩 처리한다. 뒤에 온 쪽은 잠금 뒤 `CANCELED`를 보고 아무것도 바꾸지 않고, 잠금 전에 그 주문을 읽어 둔 쪽만 행 버전 충돌로 져 다시 판정한다 |
| 장바구니 빼기가 DB 오류로 실패 | 결제 완료 확정도 롤백되어 시도가 확인 중으로 남는다. 결제사의 결제는 완료된 상태라 대사가 완료로 확정하며 그때 뺀다 |
| 장바구니 빼기와 회원의 장바구니 변경(담기·수량 바꾸기·삭제)이 겹침 | 빼기가 행을 잠가 버전을 올린다. 회원의 변경은 낙관 락에 져 다시 시도해, 빼기 뒤의 수량에 더하거나 바꾸거나 지운다. 삭제가 다시 시도했을 때 항목이 이미 빠져 없으면, 지금 서버가 없는 항목의 삭제에 주는 응답(지금은 `CART-404-1`)을 받는다. 이 구현 spec은 그 응답을 바꾸지 않는다 |

## 테스트 포인트

- API 통합 테스트: 판정 순서마다의 응답과 재고·진행 중인 주문 불변, 멱등 키 재전송, 포기의 응답과 결제 대기 시도 중단, 진행 중인 주문 조회, 다른 회원의 주문·장바구니가 보이거나 바뀌지 않음.
- 동시성 테스트(`concurrencyTest`, 실제 DB):
  - 같은 키 동시 생성, 한 회원의 다른 키 동시 생성
  - 주문 이력이 없는 여러 회원의 동시 생성, 여러 회원의 재고 경합과 순서가 다른 여러 상품
  - 포기와 승인·만료·결제 시작의 겹침, 만료 시점 경계의 승인과 생성
  - 장바구니 빼기와 장바구니 변경·다른 빼기의 겹침
  - 옛 주문을 만료 처리하며 주문하는 회원과, 인덱스에서 이웃한 회원의 같은 상품 포기
- 통합 테스트: 만료 시점이 지난 옛 주문이 있는 회원의 주문 생성이 같은 트랜잭션에서 옛 주문을 만료하고 새 주문을 만듦, 만료 뒤 재고 복구가 한 번, 결제 전을 떠나는 모든 전이 뒤 자리가 비어 새 주문을 만들 수 있음, 결제 완료 시도마다 장바구니에서 한 번 빠짐, 빼기 실패 때 결제 완료도 커밋되지 않음.
- 마이그레이션 테스트: V22가 지금 스키마 위에 적용되고, 기존 주문이 `DIRECT`이며 회원마다 가장 최근의 결제 전 주문만 자리를 쥔다.
