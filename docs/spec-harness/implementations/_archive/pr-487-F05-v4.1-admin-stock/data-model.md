# Data Model: F05-v4.1-admin-stock

> 이 문서는 **도메인(개념) 계층**이다. 물리 스키마는 `db-schema.md`가 다룬다.

## 용어

가져온 `upstream/glossary.md`와 계약 '식별'의 말을 그대로 쓴다. 코드와 이어 주는 것만 적는다.

| 용어 | 코드 | 뜻 |
| --- | --- | --- |
| 재고 | `Stock` | 상품마다 하나. 상품을 등록할 때 수량 0으로 생긴다 |
| 재고 수량 | `Stock.quantity` | 0 이상 |
| 재고 상한 | `StockRules.OPERATOR_LIMIT` | 1,000,000. 운영자의 늘리기만 따진다 |
| 재고 변경 이력 | `StockHistory` | 재고 변경 하나의 기록 |
| 사유 | `StockChangeReason` | 계약의 값 일곱. 운영자 사유인지 주문 사유인지, 늘리는 데 쓰는지 줄이는 데 쓰는지를 답한다 |
| 재고 멱등 키 | `StockHistory.idempotencyKey` | 운영자의 변경에만 있다 |
| 바꾼 쪽 | `StockHistory.operatorMemberId` 또는 `orderId` | 둘 중 하나만 있다 |
| 바뀐 때 | `StockHistory.createdAt` | 이력을 만든 때 |

## aggregate 경계

- **`Stock`과 `StockHistory`는 각각 aggregate root다.** 이력은 끝없이 늘어 재고와 함께 읽을 수 없고, 만든 뒤 바뀌지 않는다. 둘을 함께 저장하는 것은 application의 트랜잭션이 맡는다.
- `StockHistory`는 상품·회원·주문을 번호로만 가리킨다.

## 불변식

| # | 불변식 | 지키는 곳 |
| --- | --- | --- |
| 1 | 재고 수량은 음수가 되지 않는다 | `Stock.create`(음수를 거부한다), `Stock.decrease`와 재고 행 잠금 |
| 2 | 운영자의 늘리기는 재고 수량이 재고 상한을 넘게 하지 않는다. 주문으로 돌아오는 재고는 따지지 않는다 | `Stock.increaseByOperator`. 주문은 `Stock.increase` |
| 3 | 재고 변경 하나에 이력이 정확히 하나 있다 | 재고를 바꾸는 application 서비스가 같은 트랜잭션에서 이력을 저장한다 |
| 4 | 이력의 바뀐 뒤 재고 수량은 그 변경을 적용한 재고 수량이다 | 재고 행을 잠근 채 바꾼 수량으로 이력을 만든다 |
| 5 | 이력은 운영자 사유면 회원 번호와 재고 멱등 키가 있고 주문 번호가 없으며, 주문 사유면 주문 번호가 있고 메모·회원 번호·재고 멱등 키가 없다 | `StockHistory.byOperator`·`byOrder` 두 팩토리만으로 만든다 |
| 6 | 한 운영자의 재고 멱등 키는 많아야 한 이력에 묶인다 | 유일 제약 `uk_stock_history_operator_idempotency` |
| 7 | 이력은 만든 뒤 바뀌거나 지워지지 않는다 | 바꾸는 메서드가 없다 |
| 8 | 이력의 바뀐 수량은 0이 아니고 부호가 사유와 맞으며(아래 '상태 전이'의 표), 바뀐 뒤 재고 수량은 0 이상이다 | 두 팩토리. 어기면 `IllegalArgumentException`이다. 사유가 늘리는 데 쓰는지 줄이는 데 쓰는지는 `StockChangeReason`이 답한다 |

- 이력의 순서는 `id`다. 같은 상품의 이력은 재고 행을 잠근 채 저장되므로 `id`가 처리된 차례와 같다.
- 변경 수량(1~10,000)과 메모(다듬은 뒤 100자 이하)의 규칙은 `StockRules`가 갖는다. 요청을 읽는 쪽과 `byOperator`가 함께 쓴다. 메모의 공백은 U+0020 하나뿐이고 글자 수는 UTF-16 코드 단위로 센다(`docs/api-spec.md`의 상품 이름과 같다).
- 같은 재고 멱등 키로 다시 온 변경이 같은 내용인지는 `StockHistory`가 답한다. 상품, 부호를 붙인 바뀐 수량, 사유, 다듬은 메모가 모두 같아야 한다.
- 잠금 방식을 비교하는 실험용 코드는 API와 메시지가 부르지 않아 이 불변식과 아래 '상태 전이'에서 뺀다. 이력 없이 재고를 바꾼다.

## 상태 전이

재고와 이력에는 상태 값이 없다. 재고 수량은 아래 표의 경우에만 바뀐다.

| 무엇으로 | 사유 | 바뀌는 수량 |
| --- | --- | --- |
| 늘리기 | `INBOUND`·`ADJUSTMENT` | + 변경 수량 |
| 줄이기 | `DISPOSAL`·`ADJUSTMENT` | - 변경 수량 |
| 주문 생성 | `ORDER_CREATED` | - 주문 수량 |
| 주문 만료(재고 복구 메시지) | `ORDER_EXPIRED` | + 주문 수량 |
| 기존 주문 포기 | `ORDER_ABANDONED` | + 주문 수량 |
| 주문 취소 | `ORDER_CANCELED` | + 취소 수량 |

상품의 수정·삭제는 재고와 이력을 바꾸지 않는다.
