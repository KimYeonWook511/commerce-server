# Architecture: F05-v4.1-admin-stock

용어와 불변식은 `data-model.md`를 따른다. API 형태는 가져온 `upstream/openapi.yaml`이다.

## 바뀌는 것

| 레이어 | 클래스 | 무엇을 |
| --- | --- | --- |
| stock presentation | `AdminStockController` | 재고 조회를 더하고 초기 재고 만들기를 없앤다. 경로의 상품 번호는 문자열, 본문은 `JsonNode`로 받는다 |
| stock presentation | `StockChangeRequest`·`StockHistoryPageRequest` (새로) | 요청 값을 읽는다. 아래 '요청 읽기' |
| stock application usecase | `ChangeStockUseCase` (새로) | 늘리기·줄이기를 부르고, 같은 재고 멱등 키에 졌으면 `ContentionRetry`로 처음부터 다시 판정한다 |
| stock application service | `AdminStockService` (운영자용 서비스 넷을 합친다) | `getStock`·`change`·`getHistories`. 메서드마다 트랜잭션 하나 |
| stock application service | `DecreaseStockService`·`IncreaseStockService` | 주문 번호(늘릴 때는 사유도)를 받아 재고와 이력을 함께 저장한다 |
| stock domain | `Stock`·`StockHistory`·`StockChangeReason`·`StockRules` | `data-model.md`. `StockAdjustmentReason`을 `StockChangeReason`으로 바꾼다 |
| stock domain | `StockHistoryRepository` | 저장, 운영자와 재고 멱등 키로 찾기, 상품별 개수, 상품별 한 페이지 |
| stock domain exception | `DuplicateStockIdempotencyKeyException` (새로) | 같은 재고 멱등 키의 다른 변경이 먼저 커밋됐다는 신호. usecase가 언제나 잡으므로 `RuntimeException`을 직접 상속한다 |
| stock domain exception | `StockErrorCode` | 아래 '오류 코드' |
| stock infrastructure | `StockHistoryRepositoryAdapter` | `uk_stock_history_operator_idempotency` 위반만 `DuplicateStockIdempotencyKeyException`으로 바꾼다 |
| product application | `CreateProductService` (새로) | `ProductService`에서 상품 등록을 옮겨 온다. 상품을 저장한 뒤 같은 트랜잭션에서 수량 0인 재고를 저장한다. 재고까지 바꾸므로 상품 안에서 끝나는 `ProductService`와 가른다 |
| product presentation | `ProductIdPath` | 틀린 번호를 예외 대신 `null`로 주는 읽기를 더한다. 기존 `read`는 이 읽기를 써서, `null`이면 404를 던진다 |
| member domain | `MemberRepository` | 번호 목록으로 회원을 읽는 메서드를 더한다 |
| order application | `CreateOrderService`·`AbandonOrderService`·`CancelPaidOrderService` | 재고 서비스에 주문 번호와 사유를 넘긴다. 부르는 자리와 순서는 그대로다 |
| order application | `OrderCreateConcurrencyService` | 잠금 방식을 비교하는 코드로 API가 부르지 않는다. `DecreaseStockService` 대신 `StockDecreaseConcurrencyService`에 더하는 비관적 락 차감을 부른다 |
| outbox | `StockRestoreConsumeCommand`·`StockRestoreKafkaEventConsumer`·`StockRestoreOutboxConsumeService` | 메시지에 이미 있는 주문 번호를 넘겨 `ORDER_EXPIRED` 이력에 남긴다. 주문 번호가 없는 메시지는 형식이 깨진 메시지로 다룬다 |

없애는 것: `AdminInitializeStockService`·`AdminIncreaseStockService`·`AdminDecreaseStockService`·`AdminGetStockHistoryService`와 그것만 쓰던 요청·command·result.

## 요청 읽기

| 요청 | 읽는 순서 |
| --- | --- |
| 재고 조회 | 상품 번호 → 상품이 있는지 |
| 늘리기·줄이기 | 1. `Idempotency-Key`·사유·변경 수량·메모를 모두 읽어 틀린 것을 한 번에 `InvalidRequestException`으로 거부한다 2. 상품 번호를 읽는다. 틀린 번호는 거부하지 않고 `null`로 넘긴다 3. 나머지는 '늘리기·줄이기 흐름' |
| 이력 조회 | 1. 상품 번호를 읽는다 2. 페이지 번호를 읽는다. 없으면 1이고, 틀린 값은 거부하지 않고 `null`로 넘긴다 3. `getHistories`가 상품이 있는지 본 뒤, 페이지 번호가 `null`이면 `InvalidRequestException`(`data.page`)으로 거부한다 |

- 로그인과 권한은 인증 필터와 `@RequireRole`이 위의 확인보다 먼저 본다.
- 변경 수량은 JSON 정수 토큰만 받아 `BigInteger`로 범위를 본 뒤 `int`로 바꾼다. 사유는 이름이 정확히 같은 문자열만 받는다.
- 본문이 JSON 객체가 아니면 어느 필드인지 가릴 수 없어 `data` 없이 거부한다.
- 메모가 없거나 `null`이면 없는 메모다. 문자열도 `null`도 아니면 거부한다.

## 늘리기·줄이기 흐름

`AdminStockService.change`는 트랜잭션 하나에서 아래 순서로 판정한다.

1. 상품 번호가 있으면 재고 행을 `FOR UPDATE`로 잠근다. 아직 아무것도 판정하지 않는다.
2. 이 운영자의 재고 멱등 키로 이력을 찾는다. 있으면 상품·바뀐 수량·사유·메모가 모두 같을 때 그 이력의 바뀐 뒤 재고 수량으로 답하고, 하나라도 다르면 `STOCK_IDEMPOTENCY_KEY_CONFLICT`. 같은지는 `StockHistory`가 답한다.
3. 상품 번호가 없거나, 상품이 없거나 삭제됐으면 `PRODUCT_NOT_FOUND`.
4. 재고를 바꾼다. 모자라면 `STOCK_NOT_ENOUGH`, 상한을 넘으면 `STOCK_LIMIT_EXCEEDED`.
5. 재고와 이력을 저장하고 바뀐 뒤 재고 수량으로 답한다.

**재고 행을 잠그기(1번) 전에 DB를 읽는 코드를 넣지 않는다.** MySQL의 `REPEATABLE READ`는 잠그지 않는 첫 조회 때의 상태를 트랜잭션 끝까지 보여 준다. 키를 먼저 찾으면, 기다리는 동안 앞 요청이 커밋한 이력이 보이지 않는다. 그러면 재고 10에서 같은 키의 폐기 10이 겹칠 때 뒤 요청이 처음과 같은 200 대신 `STOCK_NOT_ENOUGH`를 받는다.

같은 재고 멱등 키의 요청이 서로 다른 상품에 동시에 오면 잠그는 행이 달라 둘 다 키 조회(2번)를 지난다. 이때는 이력을 저장할 때 유일 제약에서 하나만 이기고, 진 쪽은 `DuplicateStockIdempotencyKeyException`으로 롤백된다. `ChangeStockUseCase`가 처음부터 다시 부르면 키 조회(2번)에서 이긴 이력을 본다. 묶인 키는 풀리지 않으므로 다시 질 일이 없고, 그래도 세 번 다 지면 `INTERNAL_ERROR`다.

상품은 잠그지 않는다. 상품 삭제와 겹치면 늘리기가 먼저 처리된 것과 같은 결과이거나 `PRODUCT_NOT_FOUND`다.

## 주문이 재고를 바꾸는 흐름

- 재고 행을 잠그는 순서(상품 번호 순)와 트랜잭션의 맨 뒤에서 바꾸는 배치는 그대로다. 재고 행마다 이력 `INSERT`가 하나 늘 뿐이다.
- 이력은 같은 트랜잭션에 저장되므로 주문이 롤백되면 함께 사라진다.
- 재고 복구 메시지는 지금처럼 처리 기록(`tbl_processed_event`)의 유일 제약이 한 번만 반영되게 한다. 이력도 그 트랜잭션에 있어 하나만 남는다.
- 재고 행이 없으면 지금처럼 주문 생성은 `ORDER_OUT_OF_STOCK`이고 복구는 실패한다.

### 잠그는 시간

주문 하나가 재고 행을 잠근 동안의 DB 왕복은 지금 "잠금 조회 → 재고 수정 → 커밋"이고, 여기에 한 번이 더해진다. 측정과 판단은 `adr.md` ADR-L1에 있다.

## 조회

- 재고 조회와 이력 조회는 `REPEATABLE READ` 읽기 전용 트랜잭션이다. 재고 수량과 품절 여부, 전체 이력 수와 이력 줄이 같은 때의 값이다.
- 품절로 보이는지는 `Product.isShownSoldOut`이 답한다.
- 이력은 `id` 내림차순으로 20개씩 자른다. 건너뛸 수는 `BigInteger`로 전체 이력 수와 견준 뒤에만 `long`으로 바꾼다.
- 운영자의 이름은 그 페이지에 나온 회원 번호로 한 번에 읽는다. 회원 이름을 바꾸거나 회원을 지우는 기능이 없어 저장해 두지 않는다.
- `changedAt`은 초까지, 시간대를 붙여 싣는다.

## 오류 코드

| 상수 | 응답 |
| --- | --- |
| `STOCK_NOT_ENOUGH` (`OUT_OF_STOCK`의 이름을 바꾼다) | 409 `STOCK_NOT_ENOUGH`. 주문 생성은 지금처럼 `ORDER_OUT_OF_STOCK`으로 바꾼다 |
| `STOCK_LIMIT_EXCEEDED` | 409 `STOCK_LIMIT_EXCEEDED` |
| `STOCK_IDEMPOTENCY_KEY_CONFLICT` | 409 `STOCK_IDEMPOTENCY_KEY_CONFLICT` |
| `STOCK_CONTENTION_EXHAUSTED` | 500 `INTERNAL_ERROR` |
| `STOCK_NOT_FOUND` | 500 `INTERNAL_ERROR`. 재고 행이 없는 상품은 정상 흐름에 없다. 주문 생성은 지금처럼 `ORDER_OUT_OF_STOCK`으로 바꾼다 |

- `STOCK_ALREADY_EXISTS`·`INVALID_STOCK_QUANTITY`·`INVALID_HISTORY_QUANTITY_CHANGE`는 쓰는 곳이 없어져 지운다.

## 부하 측정 스크립트

`load-test/lib/popular-order.js`는 주문 생성 계약의 필수 값인 본 금액과 주문 경로를 보내지 않아 지금은 주문이 모두 거부된다. P-SCN-018을 재려면 고쳐야 한다.

- 본 금액(시드의 인기 상품 가격)과 주문 경로 `DIRECT`를 보내고, 품절 응답 코드를 `ORDER_OUT_OF_STOCK`으로 바꾼다.
- 회원 1,000명이 돌아가며 주문하므로 진행 중인 주문이 있는 회원의 두 번째 주문이 거부된다. 인기 상품 주문 시나리오의 `seed.sql`이 측정용 DB에만 주문의 진행 중 자리를 비우는 트리거를 둔다.
- 결제까지 가는 시나리오(`load-test/lib/payment.js`)는 고치지 않는다.
