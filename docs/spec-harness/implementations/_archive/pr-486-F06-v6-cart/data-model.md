# Data Model: F06-v6-cart

> 이 문서는 **도메인(개념) 계층**이다. 물리 스키마는 `db-schema.md`가 다룬다.

## 용어

가져온 `upstream/glossary.md`와 계약 '식별'의 말을 그대로 쓴다. 코드와 이어 주는 것만 적는다.

| 용어 | 코드 | 뜻 |
| --- | --- | --- |
| 장바구니 | 회원 번호 | 회원마다 하나다. 따로 저장하지 않고, 그 회원의 장바구니 상품 전체를 가리킨다 |
| 장바구니 상품 | `CartItem` | 장바구니의 한 줄 |
| 장바구니 수량 | `CartItem.quantity` | 1~99 |
| 담은 때 | `CartItem.createdAt` | 처음 담긴 때. 같으면 `id`가 큰 쪽이 나중이다 |
| 장바구니 상품 수 | `itemCount` | 그 회원의 장바구니 상품 개수 |
| 가득 찼다 | `CartRules.MAX_ITEMS` | 장바구니 상품 수가 20 이상이다 |
| 판매 종료 | `!Product.isPubliclyVisible()` | 삭제됐거나 판매 중지다 |
| 품절로 보인다 | `Product.isShownSoldOut(재고 수량)` | 판매 상태가 품절이거나 재고가 0이다 |
| 살 수 있는지 | `CartItemAvailability` | 조회할 때 계산하고 저장하지 않는다 |

## aggregate 경계

- **CartItem이 aggregate root다.** 장바구니 상품 하나가 한 aggregate이고, 회원과 상품은 번호로만 가리킨다.
- `Cart`라는 엔티티는 두지 않는다. 여러 줄에 걸친 규칙은 상품 수 상한 하나이고, 조건부 `INSERT`가 지킨다(ADR-L1).

## 불변식

| # | 불변식 | 지키는 곳 |
| --- | --- | --- |
| 1 | 장바구니 수량은 1~99다 | `CartRules`로 넣는 수량과 바꿀 수량을 확인하는 `CartService.add`·`changeQuantity`, `CartItem.create`·`quantityAfterAdding`, `addQuantity`의 조건. 요청을 읽을 때의 범위 검사는 판정 순서를 맞추려고 먼저 하는 것이다 |
| 2 | 한 장바구니에 같은 상품은 한 줄이다 | 유일 제약 `uk_cart_item_member_product` |
| 3 | 장바구니가 가득 찼으면 새 상품이 늘지 않는다 | `insertIfNotFull`의 조건과 `REPEATABLE READ` |
| 4 | 담은 때는 처음 담긴 뒤 바뀌지 않는다 | `created_at`을 쓰는 문장이 `INSERT`뿐이다 |

불변식 3은 "언제나 20개 이하"라는 뜻이 아니다. 이 작업 전에 20개를 넘은 장바구니도 그대로 둔다.

## 상태 전이

장바구니 상품에는 상태 값이 없다.

| 지금 | 다음 | 무엇으로 |
| --- | --- | --- |
| 없음 | 있음 | 담기 |
| 있음 | 수량이 바뀜 | 담기, 수량 변경, 결제 완료(주문 수량이 더 적을 때) |
| 있음 | 없음 | 삭제, 결제 완료(주문 수량이 같거나 많을 때) |

상품·재고의 변경과 주문 생성은 장바구니 상품을 바꾸지 않는다.
