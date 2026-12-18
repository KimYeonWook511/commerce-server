# DB Schema: F07-v7-order-creation

> 이 문서는 **물리 스키마 계층**이다 — 테이블·컬럼·인덱스·제약·마이그레이션.
> 도메인 개념(엔티티·식별 규칙·상태 전이)은 `data-model.md`가 다룬다. 이 문서는 그 도메인 모델을
> RDB로 내린 결과를 적는다. `plan.md`의 하위 문서다.
>
> 내용은 이번 spec이 추가·변경하는 스키마 **변경분(delta)**이다.
> 전체 스키마의 현재 진실은 루트 `docs/db-schema.md`이며, Root Sync 단계에서 그쪽을 현재 상태로 갱신한다(이번에 안 바뀐 부분은 보존).

---

## 개요

마이그레이션 `V22__add_order_source_and_in_progress_slot.sql` 하나다. 새 테이블은 없다.

## 신규 테이블

없음.

## 변경 테이블

### `tbl_order`

| 바뀜 | 컬럼 | 형 | 뜻 |
| --- | --- | --- | --- |
| 더함 | `order_source` | `varchar(255) NOT NULL` | 주문 경로(`CART`·`DIRECT`). `@JdbcTypeCode(SqlTypes.VARCHAR)`로 매핑하고 길이를 적지 않는다 |
| 더함 | `in_progress_member_id` | `bigint NULL` | 진행 중 자리. 결제 전 주문이 회원 번호를 쥐고, 결제 전을 떠나면 NULL |

## 인덱스

| 바뀜 | 인덱스 | 쓰는 곳 |
| --- | --- | --- |
| 더함 | `uk_order_in_progress_member (in_progress_member_id)` UNIQUE on `tbl_order` | 회원마다 진행 중 자리를 한 주문만 쥐게 한다. 주문 생성의 진행 중 판정과 진행 중인 주문 조회가 이 인덱스로 읽는다. NULL은 여러 행이 가질 수 있다 |

## 데이터 무결성

- 진행 중 자리와 `uk_order_member_idempotency (member_id, idempotency_key)` 위반은 persistence adapter가 `DuplicateOrderAttemptException`으로 옮기고, 주문 생성이 처음부터 다시 판정한다.
- 자리를 비우는 것은 `Order`의 전이 메서드뿐이다(`data-model.md`).

## 마이그레이션 고려사항

- `order_source`를 `DEFAULT 'DIRECT'`로 더해 기존 행을 채운 뒤 기본값을 지운다. 기존 주문은 만들 때 이미 장바구니에서 뺐기 때문에 `DIRECT`다. 기본값을 남기지 않아, 코드가 값을 빠뜨리면 `NOT NULL` 위반으로 드러난다.
- `in_progress_member_id`는 회원마다 가장 최근(id가 가장 큰) `INIT` 주문에만 그 회원 번호로 채운 뒤 유일 제약을 건다. 한 회원에게 `INIT` 주문이 여럿이어도 마이그레이션이 실패하지 않는다. 나머지 `INIT` 주문은 자리 없이 남고 만료 배치가 정리한다. 운영 DB에 주문 데이터가 없다(`spec.md` Clarifications).
