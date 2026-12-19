# DB Schema: F08-v5-order-history

> 이 문서는 **물리 스키마 계층**이다 — 테이블·컬럼·인덱스·제약·마이그레이션.
> 도메인 개념(엔티티·식별 규칙·상태 전이)은 `data-model.md`가 다룬다. 이 문서는 그 도메인 모델을
> RDB로 내린 결과를 적는다. `plan.md`의 하위 문서다.
>
> 내용은 이번 spec이 추가·변경하는 스키마 **변경분(delta)**이다.
> 전체 스키마의 현재 진실은 루트 `docs/db-schema.md`이며, Root Sync 단계에서 그쪽을 현재 상태로 갱신한다(이번에 안 바뀐 부분은 보존).

---

## 개요

컬럼은 바뀌지 않는다. `tbl_payment`에 인덱스 하나를 더한다(`V23__add_payment_member_order_index.sql`).

## 신규 테이블

해당 없음.

## 변경 테이블

- `tbl_payment`: 인덱스 `idx_payment_member_order (member_id, order_id, status)`를 더한다. 주문 내역 목록이 회원의 보일 만한 시도가 있는 주문 번호를 주문 번호마다 한 번씩, 큰 것부터 나눠 읽는다. 세 컬럼이 모두 인덱스에 있어 테이블 행을 읽지 않고, 회원이 주문을 많이 가져도 이어 볼 위치부터 필요한 만큼만 거꾸로 훑는다.

## 인덱스

| 인덱스 | 쓰는 쿼리 |
| --- | --- |
| `idx_payment_member_order (member_id, order_id, status)` | 목록의 주문 번호 나눠 읽기 |
| `idx_payment_order (order_id)` (있음) | 주문들의 결제 시도 읽기 |
| `idx_refund_payment (payment_id)` (있음) | 결제 시도들의 환불 행 수와 완료가 아닌 환불 행이 있는지 읽기 |
