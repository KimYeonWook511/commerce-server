# DB 스키마: F02-v8-refund-admin-retry

마이그레이션 `V20__add_refund_retry_columns.sql` 하나다.

## `tbl_refund`

| 바뀜 | 컬럼·인덱스 | 형 | 뜻 |
| --- | --- | --- | --- |
| 더함 | `reject_reason` | `varchar(255) NULL` | 환불 거절 사유 |
| 더함 | `retry_started_at` | `datetime(6) NULL` | 운영자 환불 시작 시각 |
| 더함 | `idx_refund_status_created (status, created_at, id)` | 인덱스 | 운영자 환불 대상 목록을 열린 순서로 나눠 읽는다 |

운영자 환불 대상인 이유는 컬럼이 없다. `review_code`에서 정해진다(`data-model.md` '까닭과 운영자 환불 대상인 이유').

## 이미 있는 행

- `reject_reason`·`retry_started_at`은 비운 채 둔다. 토스가 실제로 준 `message`를 저장해 두지 않았기 때문이다.
- 이미 `MANUAL_REVIEW`이고 까닭이 토스 문서에 있는 오류 코드의 답에서 온 행은 마지막 답의 뜻을 채운다. 취소될 수 없다는 답(`CANCEL_DEADLINE_EXPIRED`·`CANCEL_NOT_ALLOWED`·`PG_REFUND_REJECTED`)은 `REJECTED`, 이미 취소됐다거나 잔액이 모자란다는 답(`REFUNDABLE_AMOUNT_EXCEEDED`)은 `CLAIMED_CANCELED`다. 넘길 때 지워져 비어 있으면 운영자 환불이 같은 키로 보내 같은 오류만 돌려받는다.
- `UNSETTLED_TOO_LONG` 행은 넘기기 전의 답이 지워져 알 수 없어 비운 채 둔다. 운영자 환불은 같은 키로 보내고, 토스가 문서에 있는 오류 코드로 답하면 그 답이 남아 다음 운영자 환불은 새 키로 보낸다.
- 이런 행은 운영 DB에 없다.

```sql
ALTER TABLE `tbl_refund`
  ADD COLUMN `reject_reason` varchar(255) DEFAULT NULL AFTER `review_detail`,
  ADD COLUMN `retry_started_at` datetime(6) DEFAULT NULL AFTER `completion_notify_at`,
  ADD INDEX `idx_refund_status_created` (`status`, `created_at`, `id`);

UPDATE `tbl_refund`
SET `pending_answer` = CASE `review_code` WHEN 'REFUNDABLE_AMOUNT_EXCEEDED' THEN 'CLAIMED_CANCELED' ELSE 'REJECTED' END
WHERE `status` = 'MANUAL_REVIEW'
  AND `review_code` IN ('CANCEL_DEADLINE_EXPIRED', 'CANCEL_NOT_ALLOWED', 'PG_REFUND_REJECTED',
                        'REFUNDABLE_AMOUNT_EXCEEDED');
```

`AFTER` 위치는 실행 단계에서 지금 DDL을 보고 맞춘다.
