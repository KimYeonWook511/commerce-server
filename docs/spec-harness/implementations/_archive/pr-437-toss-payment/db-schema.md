# DB Schema: toss-payment

> 마이그레이션 규칙은 `docs/conventions/persistence.md`를 따른다. 실제 DDL은 Flyway 스크립트가 정본이다.

---

## V18: 네이버페이 행을 지우고 결제 컬럼을 토스에 맞춘다

순서가 중요하다. 지운 뒤에 바꿔야 64자를 넘는 값이나 옛 enum 값이 남지 않는다.

1. 네이버페이 결제와 그에 딸린 행을 상태와 상관없이 지운다(P-FR-002). 운영 데이터가 없는 개발 단계라 네이버페이 행은 모두 테스트 데이터다.
   - `tbl_pg_call_log` 중 `payment_id`가 `pg = 'NAVERPAY'`인 결제의 것
   - `tbl_refund` 중 같은 결제의 것
   - `tbl_payment` 중 `pg = 'NAVERPAY'`
2. `tbl_payment`를 바꾼다.

| 바꾸는 것 | 뒤 | 비고 |
| --- | --- | --- |
| `payment_key VARCHAR(64)` | `payment_number VARCHAR(64) NOT NULL` | 유일 제약 `uk_payment_payment_key` → `uk_payment_payment_number` |
| `pg_payment_id VARCHAR(64) NULL` | `pg_payment_key VARCHAR(200) NULL` | 유일 제약·인덱스를 두지 않는다. 클라이언트가 보낸 값을 검증 전에 담으므로 제약이 있으면 남의 키를 먼저 실어 정당한 승인을 막을 수 있다 |
| `last_requested_at` | `approval_requested_at DATETIME(6) NULL` | 승인 요청이 IN_PROGRESS가 된 시각. `markInProgress`가 한 번만 찍는다 |
| `attempt_seq` | 지운다 | |
| `close_detail VARCHAR(255)` | `close_detail VARCHAR(1000) NULL` | 드러난 결제 번호(64)와 결제 키(200), 토스 오류 코드와 문구(510)를 자르지 않고 담는다(`data-model.md` '필드') |
| — | `failure_reason VARCHAR(510) NULL` | 구매자에게 보이는 거절 사유 |
| — | `rejected_without_reason BOOLEAN NOT NULL DEFAULT FALSE` | 승인 답이 이유 없는 거절이었나 |

3. 남은 토스 결제 행의 `close_code`와 `tbl_refund.reason` 값 `ORDER_NOT_PAYABLE`을 `ORDER_NOT_INIT`로 바꾼다. 결제 API 오류 코드 `ORDER_NOT_PAYABLE`과 이름이 겹치지 않게 한다(`data-model.md` '종결 코드').
4. 대사 대상 인덱스 `idx_payment_status_reconcile (status, reconcile_count, last_reconcile_at)`는 그대로 둔다.

`pg`·`close_code`·`status`는 문자열 enum 컬럼이라 DDL을 바꾸지 않는다. 지운 enum 값(`NAVERPAY`, `PG_UNAVAILABLE`, `UNCONFIRMED_CLOSED`, `SESSION_TIMEOUT`)과 바꾼 값(`ORDER_NOT_PAYABLE`)이 남은 행이 없는지 마이그레이션 끝에서 세어, 0이 아니면 마이그레이션을 실패시킨다. 방법은 `n = 0` CHECK 제약을 건 임시 테이블에 개수를 넣는 것이다.

`tbl_refund`와 `tbl_pg_call_log`는 DDL을 바꾸지 않는다. 환불을 보내는 데 쓰던 컬럼(`pg_idempotency_key`, `attempt_seq`, `last_requested_at`, `last_reconcile_at`, `reconcile_count`, `pg_transaction_id`)은 보내는 코드를 새로 만드는 F02에서 다시 정한다. 이번에는 접수할 때 지금처럼 채운다.

`tbl_pg_call_log.raw_response`에는 응답에서 허용한 필드만 담고, 본문을 읽지 못하면 HTTP 상태와 본문 길이만, 응답이 없으면 `CONNECT_FAILURE`·`READ_TIMEOUT` 중 하나만 담는다(ADR-L11). 결제 키 조회는 기록하지 않는다.

---

## 되돌리기

지운 네이버페이 행은 되살릴 수 없다. 그 결제사 연동 코드도 함께 지우므로 되살려도 처리할 길이 없다. 운영 데이터가 생긴 뒤 결제사를 다시 지울 때는 지울 행을 그때 다시 정한다.

## 검증

P-SCN-005: 네이버페이 결제·환불·호출 기록과 토스 결제 행을 넣은 DB에 V18을 돌린 뒤, 토스 결제의 `pg_payment_key`가 옛 `pg_payment_id` 값 그대로이고 네이버페이 행이 없는지 본다. 네이버페이 결제는 SUCCEEDED·EXPIRED(READY 환불이 딸린 것) 등 상태를 섞어 넣는다. 테스트는 전용 컨테이너를 V17까지 올리고 데이터를 넣은 뒤 V18을 돌린다(`docs/conventions/testing.md` '컨테이너 — TestcontainersSupport').
