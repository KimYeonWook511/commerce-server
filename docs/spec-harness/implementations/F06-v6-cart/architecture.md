# Architecture: F06-v6-cart

용어는 `data-model.md` '용어'를 따른다. API 형태는 가져온 `upstream/openapi.yaml`이다.

## 바뀌는 것

| 레이어 | 클래스 | 무엇을 |
| --- | --- | --- |
| presentation | `CartController` | 본문은 `JsonNode`, 경로의 상품 번호와 `productIds`는 문자열로 받아 아래 요청 클래스가 읽는다. `DELETE /cart/items/{productId}`를 없애고 `DELETE /cart/items?productIds=`를 둔다 |
| presentation | `CartItemAddRequest`·`CartItemUpdateRequest`·`CartItemRemoveRequest` | 요청 값을 읽어 담기는 command로 바꾸고, 수량 변경과 삭제는 command 없이 값만 꺼낸다. 정수를 읽는 공통 부분은 `CartRequestValues`에 둔다. 아래 '요청 읽기' |
| application usecase | `AddCartItemUseCase` | 담기를 부르고, 겹쳐서 졌으면 `ContentionRetry`로 다시 한다. 끝나면 상품 수를 센다 |
| application usecase | `UpdateCartItemQuantityUseCase`·`RemoveCartItemsUseCase` | 쓰기를 부르고, 데드락으로 졌으면 `ContentionRetry`로 다시 한다. 끝나면 상품 수를 센다 |
| application service | `CartService` (기존 서비스 넷을 합친다) | `add`·`changeQuantity`·`remove`·`countItems`·`getMyCart`. 메서드마다 트랜잭션 하나 |
| application dto | `CartItemAddCommand`·`CartItemSummaryResult`·`CartItemCountResult`·`CartItemResult`·`CartResult` | 계약의 필드. `totalAmount`와 `unavailable`은 없앤다 |
| domain | `CartRules` (새로) | 수량 1~99, 상품 수 상한 20, `BigInteger` 수량이 범위 안인지 |
| domain | `CartItem` | `@Version`을 뺀다. `create`, 더한 수량을 확인하는 `quantityAfterAdding`, 결제 완료가 쓰는 `subtractOrdered`를 둔다 |
| domain | `CartItemAvailability` (새로) | 살 수 있는지 네 값과 판정 `of(판매 종료인지, 품절로 보이는지, 재고 수량, 장바구니 수량)` |
| domain | `CartItemRepository` | 아래 '쓰는 SQL'의 메서드. `save`·`delete`·`findAllByMemberIdAndProductIdInForUpdate`는 결제 완료의 빼기만 쓴다. `save`의 주석에 이미 있는 행의 수량을 저장할 때만 쓰고 새 상품은 `insertIfNotFull`로 넣는다고 적는다 |
| domain exception | `CartErrorCode` | `CART_QUANTITY_OUT_OF_RANGE`·`CART_PRODUCT_NOT_FOR_SALE`·`CART_PRODUCT_SOLD_OUT`·`CART_FULL`·`CART_ITEM_NOT_FOUND`와, 다 졌을 때의 `CART_CONTENTION_EXHAUSTED`(응답은 `INTERNAL_ERROR`) |
| domain exception | `CartChangedConcurrentlyException` (새로) | 담기·수량 변경·삭제가 겹쳐서 졌다는 신호. usecase가 언제나 잡으므로 `RuntimeException`을 직접 상속한다 |
| infrastructure | `CartItemRepositoryAdapter`·`JpaCartItemRepository` | 조건부 SQL. 유일 제약 위반과 데드락을 `CartChangedConcurrentlyException`으로 바꾼다 |
| infrastructure | `CartItemSubtractorAdapter` | 잠그고 빼는 흐름은 그대로다. 낙관 락을 설명하는 주석을 고친다. 잠그는 조회에는 힌트를 붙인다(아래 '쓰는 SQL') |

## 요청 읽기

`INVALID_REQUEST`는 틀린 필드마다 사유를 모아 `InvalidRequestException`으로 던진다. 정수는 JSON 정수 토큰만 받아 `BigInteger`로 읽는다.

| 요청 | 읽는 순서 |
| --- | --- |
| 담기 | 1. `productId`가 양의 정수이고 `quantity`가 정수인지(`INVALID_REQUEST`) 2. 수량 범위(`CART_QUANTITY_OUT_OF_RANGE`) 3. 64비트를 넘는 상품 번호는 `CART_PRODUCT_NOT_FOR_SALE` |
| 수량 변경 | 1. `quantity`가 정수인지 2. 수량 범위 3. 경로의 상품 번호가 ASCII 숫자로 된 64비트 안의 양의 정수가 아니면 `CART_ITEM_NOT_FOUND` |
| 삭제 | `productIds`를 쉼표로 나눠 모두 ASCII 숫자로 된 양의 정수인지 본다. 하나라도 아니거나, 앞·중간·끝 어디에든 빈 값이 있으면 `INVALID_REQUEST`. 64비트를 넘는 번호는 버리고 같은 번호는 하나로 합친다 |

로그인 여부는 인증 필터와 `@AuthenticatedMemberId`가 위 표의 확인보다 먼저 본다.

## 담기 흐름

`CartService.add`는 `@Transactional(isolation = Isolation.REPEATABLE_READ)`다. DB를 읽기 전에 넣는 수량이 1~99인지 `CartRules`로 확인한다(`CART_QUANTITY_OUT_OF_RANGE`).

1. 상품을 읽어 없거나 `isPubliclyVisible()`이 아니면 `CART_PRODUCT_NOT_FOR_SALE`.
2. 재고 수량을 읽어 `isShownSoldOut(재고)`이면 `CART_PRODUCT_SOLD_OUT`. 재고 행이 없으면 0이다.
3. 그 상품이 장바구니에 있는지 읽는다.
4. **있으면** `quantityAfterAdding`으로 더한 수량을 확인하고(99를 넘으면 `CART_QUANTITY_OUT_OF_RANGE`), 조건부 `UPDATE`를 한다. 바뀐 행이 없으면 읽은 뒤에 다른 요청이 그 상품을 바꾸거나 지운 것이라 `CartChangedConcurrentlyException`.
5. **없으면** 조건부 `INSERT`를 한다. 조건은 "상품이 20개보다 적거나, 그 상품이 이미 있다"이다. 들어간 행이 없으면 `CART_FULL`. 유일 제약 위반이나 데드락이면 `CartChangedConcurrentlyException`.
   - "이미 있다"는 3에서 읽은 뒤에 다른 요청이 같은 상품을 담은 경우다. 이 조건이 없으면 19개에서 같은 새 상품을 겹쳐 담을 때, 늦은 쪽이 수량을 더하지 못하고 `CART_FULL`을 받는다.
6. 있던 상품이면 바뀐 수량을 같은 트랜잭션에서 다시 읽어 답한다.

`AddCartItemUseCase`는 `CartChangedConcurrentlyException`만 `ContentionRetry`로 처음부터 다시 한다(모두 세 번). 다 지면 `CART_CONTENTION_EXHAUSTED`로 500이다. 이 500은 담기 셋 이상이 같은 빈 구간에서 겹칠 때 드물게 나온다(ADR-L1의 측정).

**`UPDATE`를 먼저 해 보고 바뀐 행이 없으면 `INSERT`하는 순서로 바꾸지 않는다.** `REPEATABLE READ`에서 없는 행의 `UPDATE`는 빈 구간을 잠그고, 겹친 두 담기가 서로의 구간에 막혀 데드락이 는다. ADR-L1의 섞은 부하 실험에서는 이 순서에서만 세 번 다 지는 요청이 나왔다.

## 수량 변경·삭제 흐름

- 수량 변경: 바꿀 수량이 1~99인지 `CartRules`로 확인한 뒤 `UPDATE` 한 문장을 보낸다. 맞는 행이 없으면 `CART_ITEM_NOT_FOUND`.
- 삭제: `DELETE … WHERE member_id = ? AND product_id IN (…)` 한 문장이라 모두 지워지거나 하나도 지워지지 않는다. 지울 번호가 남지 않았으면 문장을 보내지 않는다.
- 둘 다 데드락으로 지면 `CartChangedConcurrentlyException`이고, usecase가 담기와 같은 횟수로 다시 한다. 한 문장이라 롤백된 뒤 다시 보내도 결과가 같다.

## 쓰는 SQL

| 메서드 | SQL |
| --- | --- |
| `addQuantity` | `UPDATE tbl_cart_item SET quantity = quantity + :delta, updated_at = :now WHERE member_id = :memberId AND product_id = :productId AND quantity + :delta <= :maxQuantity` |
| `insertIfNotFull` | `INSERT INTO tbl_cart_item (member_id, product_id, quantity, created_at, updated_at) SELECT :memberId, :productId, :quantity, :now, :now FROM tbl_cart_item c WHERE c.member_id = :memberId HAVING COUNT(*) < :maxItems OR SUM(c.product_id = :productId) > 0` |
| `changeQuantity` | `UPDATE tbl_cart_item SET quantity = :quantity, updated_at = :now WHERE member_id = :memberId AND product_id = :productId` |
| `deleteAll` | `DELETE /*+ INDEX(tbl_cart_item uk_cart_item_member_product) */ FROM tbl_cart_item WHERE member_id = :memberId AND product_id IN (:productIds)` |
| `findAllByMemberIdAndProductIdInForUpdate` (결제 완료) | `SELECT /*+ INDEX(tbl_cart_item uk_cart_item_member_product) */ * FROM tbl_cart_item WHERE member_id = :memberId AND product_id IN (:productIds) ORDER BY product_id FOR UPDATE` |

- 앞의 네 문장은 JPA Auditing을 거치지 않으므로 시각을 직접 넣는다. `created_at`은 `insertIfNotFull`만 쓰므로 다시 담아도 담은 때가 바뀌지 않는다.
- `insertIfNotFull`은 `CartItem.create`로 만든 객체를 받는다. MySQL 문법이라 native query로 둔다. `deleteAll`과 결제 완료의 조회도 힌트를 넣으려고 native query로 둔다. `addQuantity`와 `changeQuantity`는 JPQL이다. 앞의 네 문장은 모두 `@Modifying(flushAutomatically = true, clearAutomatically = true)`다.
- `insertIfNotFull`은 상품 수를 서브쿼리로 세지 않는다. MySQL 문서는 `INSERT`가 넣는 테이블을 `SELECT`의 `FROM`에서 읽는 것은 허용하고 서브쿼리에서 읽는 것은 허용하지 않는다고 적는다. `GROUP BY`가 없어 장바구니가 비어도 한 행이 나오고 `COUNT(*)`는 0이다.
- `deleteAll`과 결제 완료 조회의 힌트는 함께 둔다. 힌트가 없으면 테이블에 행이 적을 때 MySQL이 인덱스를 쓰지 않고 테이블 전체를 훑어, 상품 번호 순이 아닌 순서로 행을 잠근다. 한쪽만 그렇게 잠그면 데드락에서 결제 완료가 롤백될 수 있다. `ORDER BY`는 결과의 순서만 정하고 잠그는 순서는 정하지 않는다(ADR-L1).
- 데드락은 원인 `SQLException`의 MySQL 오류 번호 1213으로 가른다. 락 대기 시간 초과(1205)는 바꾸지 않고 그대로 올린다.

## 격리 수준

| 트랜잭션 | 격리 수준 | 무엇이 여기에 기대나 |
| --- | --- | --- |
| 담기 | `REPEATABLE READ`를 적는다 | **상품 수 20개 상한.** `INSERT … SELECT`가 센 행과 그 행들 사이의 빈 구간을 커밋할 때까지 잠가, 겹친 담기가 앞 담기의 커밋을 기다린 뒤 최신 개수로 판단한다. `READ COMMITTED`에서는 잠그지 않고 세어 21개가 된다 |
| 조회 | `REPEATABLE READ`를 적는다 | 장바구니 상품·상품·재고가 같은 때의 값인 것(ADR `20261219-pr479-order-history-single-snapshot.md`와 같은 방식) |
| 수량 변경·삭제 | 적지 않는다 | 없다. 한 문장이라 어느 격리 수준에서도 결과가 같다 |
| 결제 완료의 빼기 | 바꾸지 않는다 | 장바구니 상품을 `FOR UPDATE`로 읽어 최신 수량을 본다 |

`REPEATABLE READ`는 MySQL(InnoDB)의 기본값이고, 이 저장소의 설정은 그 값을 바꾸지 않는다. `@Transactional`에 격리 수준을 적지 않으면 DB의 기본값을 따르므로, 위 표에서 "적지 않는다"인 트랜잭션도 지금은 `REPEATABLE READ`로 돈다.

그래도 담기와 조회에는 코드에 적는다. DB나 연결 설정에서 기본값이 `READ COMMITTED`로 바뀌면, 오류 없이 20개 상한만 깨지기 때문이다. PostgreSQL이나 Oracle처럼 기본값이 `READ COMMITTED`인 DB도 있어, 코드에 적어 두면 이 트랜잭션이 무엇에 기대는지도 드러난다.

## 응답의 장바구니 상품 수

담기·수량 변경·삭제의 `itemCount`는 쓰기를 커밋한 뒤 새 트랜잭션에서 센다. 쓰기 트랜잭션 안에서 잠그지 않고 세면 겹친 요청의 변경을 못 봐, 서로 다른 두 상품을 동시에 지우면 두 응답 모두 하나 많은 수를 준다. 커밋 뒤에 세면 기능 spec의 두 약속(F06-SCN-030)이 이렇게 지켜진다.

- **먼저 처리된 것의 결과는 빠지지 않는다.** 먼저 처리된 요청은 이 요청보다 먼저 커밋했고, 이 요청이 커밋한 뒤에 시작한 트랜잭션은 그때까지 커밋된 것을 모두 본다. 겹친 두 요청 가운데 나중에 커밋한 쪽의 응답에는 언제나 둘의 결과가 모두 들어 있다.
- **겹친 다른 요청의 결과는 반영될 수 있다.** 커밋하고 세기 전에 다른 요청이나 결제 완료가 커밋하면 그 결과가 들어간다. 담기의 응답이 수량 2, 상품 수 0일 수 있다.

그래서 usecase에는 `@Transactional`을 두지 않고, 세는 것을 쓰기 메서드 안으로 옮기지 않는다.

세다가 실패하면 500이고, 계약은 그때 처리됐는지 알 수 없다고 정했다.

## 조회 흐름

1. 회원의 장바구니 상품을 `createdAt desc, id desc`로 읽는다. 비었으면 빈 목록과 0이다.
2. 상품과 재고 수량을 한 번씩 읽는다. 상품 행이 없는 장바구니 상품은 빼고 경고 로그를 남긴다.
3. 상품마다 살 수 있는지를 정해 `DISCONTINUED`면 가격·사진·줄 금액을 `null`로, `INSUFFICIENT_STOCK`이면 재고 수량을 싣는다.
4. 상품 수는 응답 목록의 크기다.

## 결제 완료와 겹칠 때

- 결제 완료가 장바구니 상품을 먼저 잠갔으면, 그 상품의 담기·수량 변경·삭제는 결제 완료의 커밋을 기다린 뒤 최신 수량으로 처리한다. 이미 빠져 없으면 담기는 새 상품으로 다시 처리하고, 수량 변경은 `CART_ITEM_NOT_FOUND`다.
- 장바구니 요청이 먼저면 결제 완료가 그 커밋을 기다린 뒤 최신 수량에서 뺀다.
- 결제 완료는 주문 → 결제 → 장바구니 상품 순으로 잠그고, 장바구니 요청은 주문·결제를 잠그지 않는다.
- 결제 완료와 여러 상품의 삭제는 모두 유일 인덱스를 따라 상품 번호 순으로 잠가 서로 데드락이 나지 않는다. 담기와 결제 완료가 데드락이 나면 고친 행이 적은 담기가 롤백되어 다시 처리된다.

## 예외 및 실패 처리

- 업무 거부는 `CartException`으로 던지고 `GlobalExceptionHandler`가 답한다.
- 락 대기 시간 초과는 다시 하지 않고 기존 공통 처리기가 500으로 답한다.
- 담기·수량 변경·삭제의 INFO 로그(회원 번호, 상품 번호)를 둔다.

## 테스트 포인트

`verification.md`가 정본이다. 조건부 SQL과 격리 수준은 MySQL에 기대므로 Testcontainers로 본다.
