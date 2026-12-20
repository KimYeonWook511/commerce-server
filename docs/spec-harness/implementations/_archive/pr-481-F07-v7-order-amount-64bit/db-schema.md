# DB Schema: F07-v7-order-amount-64bit

> 이 문서는 **물리 스키마 계층**이다 — 테이블·컬럼·인덱스·제약·마이그레이션.
> 도메인 개념(엔티티·식별 규칙·상태 전이)은 `data-model.md`가 다룬다. 이 문서는 그 도메인 모델을
> RDB로 내린 결과를 적는다. `plan.md`의 하위 문서다.
>
> 내용은 이번 spec이 추가·변경하는 스키마 **변경분(delta)**이다.
> 전체 스키마의 현재 진실은 루트 `docs/db-schema.md`이며, Root Sync 단계에서 그쪽을 현재 상태로 갱신한다(이번에 안 바뀐 부분은 보존).

---

## 개요

마이그레이션 `V24__widen_order_payment_refund_amounts.sql` 하나다. 새 테이블·인덱스·제약은 없고 금액 컬럼의 타입만 `int`에서 `bigint`로 넓힌다. NULL 허용과 기본값은 지금 정의를 그대로 옮긴다.

## 신규 테이블

없음.

## 변경 테이블

### `tbl_order`

| 컬럼 | 형 |
| --- | --- |
| `total_price` | `int NOT NULL` → `bigint NOT NULL` |

### `tbl_payment`

| 컬럼 | 형 |
| --- | --- |
| `amount` | `int NOT NULL` → `bigint NOT NULL` |
| `approved_amount` | `int DEFAULT NULL` → `bigint DEFAULT NULL` |
| `refund_opened_amount` | `int NOT NULL DEFAULT 0` → `bigint NOT NULL DEFAULT 0` |
| `refund_succeeded_amount` | `int NOT NULL DEFAULT 0` → `bigint NOT NULL DEFAULT 0` |

### `tbl_refund`

| 컬럼 | 형 |
| --- | --- |
| `amount` | `int NOT NULL` → `bigint NOT NULL` |

### 그대로 두는 금액 컬럼

| 컬럼 | 형 | 두는 까닭 |
| --- | --- | --- |
| `tbl_product.price` | `int` | 곱하거나 더하지 않는 저장값이다(`data-model.md` '두는 금액') |
| `tbl_order_item.unit_price` | `int` | 주문할 때의 상품 가격이다 |

## 인덱스

바뀌지 않는다. 넓히는 컬럼에 걸린 인덱스가 없다.

## 마이그레이션

- `ALTER TABLE ... MODIFY COLUMN`으로 테이블마다 한 문장씩 넓힌다. 컬럼 순서는 바꾸지 않는다.
- 기존 값은 그대로 남는다. 값을 옮기는 규칙은 없다(`spec.md` Clarifications).
- 이 변경은 테이블을 복사하며 그동안 쓰기를 막는다. 운영 배포는 앱을 내린 뒤 새 앱이 기동하며 적용하므로 기다리는 요청이 없다.
- 엔티티 타입 변경과 같은 커밋에 넣는다. 통합 테스트와 local·prod는 `ddl-auto: validate`라 어긋나면 기동이 실패한다.
