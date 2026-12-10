# DB Schema: F02-v6-payment-refund

> 마이그레이션 규칙은 `docs/conventions/persistence.md`를 따른다. 실제 DDL은 Flyway 스크립트가 정본이다.

---

## V19: 환불을 토스로 보내는 데 필요한 컬럼과 회원 단위 취소 멱등 키

운영 DB에 환불·취소 내역 행이 없어 기존 행을 채우거나 겹치는 행을 검사하지 않는다(사용자 확인 2026-12-04).

`tbl_refund`

| 지금 | 바뀐 뒤 | 비고 |
| --- | --- | --- |
| — | `member_id BIGINT NULL` | 회원 취소 환불만 채운다. 시스템 환불은 비운다 |
| — | `pending_answer VARCHAR(255) NULL` | 보류한 답. `UNKNOWN`일 때만 채운다. 다른 enum 컬럼과 같이 `VARCHAR(255)`로 둔다 |
| — | `completion_notify_at DATETIME(6) NULL` | 완료 알림을 보낸 시각. 보내는 데 성공한 뒤 채운다 |
| — | `pg_duplicate_cancel BOOLEAN NOT NULL DEFAULT FALSE` | 이 환불의 결제사 취소가 둘 이상이었는지 |
| — | `pg_duplicate_detail VARCHAR(500) NULL` | 그때의 모든 `transactionKey` |
| — | 유일 제약 `uk_refund_member_idempotency (member_id, idempotency_key)` | 같은 회원 안의 취소 멱등 키 중복을 막는다. `member_id`가 NULL인 시스템 환불은 MySQL이 겹친다고 보지 않는다 |
| `uk_refund_payment_idempotency` | 그대로 | 시스템 환불의 중복을 막는다 |
| `idx_refund_status_reconcile` | 그대로 | 발송 배치·환불 대사·1시간 넘기기·넘긴 뒤 조회·환불 통지가 `status`로 시작하는 조건을 쓴다. 완료 알림 대상(`SUCCEEDED`)은 이 인덱스로 상태를 거른 뒤 `completion_notify_at`을 본다 |
| 어댑터의 제약 이름 대조 | `uk_refund_member_idempotency`를 더한다 | 두 유일 제약 위반 모두 `DuplicateRefundRequestException`으로 바꾼다 |

`attempt_seq`, `last_requested_at`, `reconcile_count`, `last_reconcile_at`, `pg_transaction_id`, `review_code`, `review_detail`은 이미 있다. 엔티티가 `attempt_seq`와 `last_requested_at`을 새로 매핑한다.

`tbl_order_item_cancellation`

| 지금 | 바뀐 뒤 | 비고 |
| --- | --- | --- |
| — | `items_selected BOOLEAN NOT NULL DEFAULT TRUE` | 그 취소 요청이 품목을 골랐는지. 한 환불의 줄은 모두 같은 값이다 |

기본값 `TRUE`는 로컬·테스트 DB에 남은 행을 위한 것이다. 엔티티는 늘 값을 넣는다.

`review_code`·`pending_answer`는 문자열 enum 컬럼이라 값이 바뀌어도 DDL을 바꾸지 않는다. 없애는 `REQUEST_REJECTED`가 든 행이 남아 있는지는 운영 DB에 환불 행이 없다는 확인으로 대신한다.

---

## 되돌리기

컬럼과 제약을 지우는 마이그레이션을 새로 내면 된다. 그 사이 쌓인 `member_id`·`pending_answer`·`completion_notify_at`·`pg_duplicate_cancel`·`items_selected` 값은 사라지고, 그러면 회원 단위 취소 멱등 키 검사, `UNKNOWN` 환불의 다음 행동, 보내지 못한 완료 알림과 이중 취소 기록을 잃는다.

---

## 검증

- 마이그레이션 통합 테스트가 V18까지 적용한 DB에 V19를 적용해 컬럼·제약이 생기는지 본다.
- 같은 회원의 두 결제에 같은 사유의 시스템 환불을 넣어도 둘 다 들어가고, 같은 회원·같은 취소 멱등 키의 회원 환불 둘은 막히는지 본다(P-SCN-014).
