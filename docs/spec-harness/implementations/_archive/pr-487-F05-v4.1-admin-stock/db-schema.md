# DB Schema: F05-v4.1-admin-stock

> 이번 spec이 바꾸는 스키마 **변경분(delta)**이다. 전체 스키마는 루트 `docs/db-schema.md`이며 Root Sync에서 갱신한다.

## 개요

`tbl_stock_history`를 새 모양으로 다시 만들고, 재고 행이 없는 상품에 수량 0인 행을 채운다. 마이그레이션은 `V27__record_every_stock_change.sql` 하나다.

## 변경 테이블: `tbl_stock_history`

옛 이력은 옮기지 않으므로 테이블을 지우고 다시 만든다.

| 컬럼 | 타입 | NULL | 뜻 |
| --- | --- | --- | --- |
| `id` | `BIGINT AUTO_INCREMENT` | 아니오 | PK. 같은 상품의 이력에서는 `id` 순서가 처리된 차례다 |
| `product_id` | `BIGINT` | 아니오 | 옛 `stock_id`를 대신한다 |
| `quantity_change` | `INT` | 아니오 | 늘면 양수, 줄면 음수 |
| `stock_quantity` | `INT` | 아니오 | 바뀐 뒤 재고 수량 |
| `reason` | `VARCHAR(255)` | 아니오 | 사유 |
| `memo` | `VARCHAR(100)` | 예 | 다듬은 메모 |
| `operator_member_id` | `BIGINT` | 예 | 운영자의 변경에만 있다 |
| `idempotency_key` | `VARCHAR(64)`, `utf8mb4_0900_bin` | 예 | 운영자의 변경에만 있다. 대소문자만 다른 키는 다른 키다 |
| `order_id` | `BIGINT` | 예 | 주문의 변경에만 있다 |
| `created_at`·`updated_at` | `DATETIME(6)` | 아니오 | |

`stock_id` 대신 `product_id`를 두는 것은 조회와 재고 멱등 키의 내용 비교가 모두 상품 번호로 이루어지기 때문이다.

## 인덱스

- `uk_stock_history_operator_idempotency (operator_member_id, idempotency_key) UNIQUE`: 같은 재고 멱등 키의 변경이 둘 저장되지 않게 하고, 키로 이력을 찾는다. 주문의 이력은 두 값이 `NULL`이라 제약에 걸리지 않는다.
- `idx_stock_history_product_id_id (product_id, id)`: 상품의 이력을 세고 최신순으로 잘라 읽는다.

## 데이터 채우기: `tbl_stock`

- 재고 행이 없는 상품마다 수량 0, 버전 0인 행을 넣는다. 삭제한 상품도 넣는다.
- 이미 있는 재고 행은 바꾸지 않는다.

## 데이터 무결성

- 다른 aggregate를 가리키는 `product_id`·`operator_member_id`·`order_id`에는 FK를 두지 않는다.
- 사유 목록은 `CHECK`로 두지 않는다(`docs/adr/20260602-pr184-no-enum-check-constraint.md`).

## 마이그레이션 고려사항

- 옛 서버는 새 이력 테이블에 저장하지 못하므로, 마이그레이션 뒤에는 옛 서버로 되돌릴 수 없다. 첫 운영 배포 전이라 운영 DB에는 해당하지 않는다(`spec.md` 환경 전제 9).
