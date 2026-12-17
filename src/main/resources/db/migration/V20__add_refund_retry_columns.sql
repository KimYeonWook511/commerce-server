-- 환불 거절 사유와 운영자 환불 시작 시각을 더하고, 운영자 환불 대상 목록을 열린 순서로 나눠 읽는 인덱스를 둔다.
-- 운영자 환불 대상인 이유는 review_code에서 정해져 컬럼을 두지 않는다.
ALTER TABLE `tbl_refund`
  -- 까닭이 결제사 거절일 때 토스 오류 응답의 message. 이미 있는 행은 그 문구를 저장해 두지 않아 비운다.
  ADD COLUMN `reject_reason` varchar(255) DEFAULT NULL AFTER `review_detail`,
  -- 운영자 환불이 이 환불을 집거나 보내기 직전 확인을 커밋한 시각.
  ADD COLUMN `retry_started_at` datetime(6) DEFAULT NULL AFTER `completion_notify_at`,
  ADD INDEX `idx_refund_status_created` (`status`, `created_at`, `id`);

-- 넘길 때 지워진 마지막 답의 뜻을 까닭으로 채운다. 토스가 문서에 있는 오류 코드로 답해 넘어간 행만 채울 수 있고,
-- 이 값이 있어야 운영자 환불이 같은 오류만 돌려받지 않고 새 키로 보낸다. 1시간 넘기기로 간 행은 넘기기 전의 답을
-- 알 수 없어 비운 채 둔다.
UPDATE `tbl_refund`
SET `pending_answer` = CASE `review_code` WHEN 'REFUNDABLE_AMOUNT_EXCEEDED' THEN 'CLAIMED_CANCELED' ELSE 'REJECTED' END
WHERE `status` = 'MANUAL_REVIEW'
  AND `review_code` IN ('CANCEL_DEADLINE_EXPIRED', 'CANCEL_NOT_ALLOWED', 'PG_REFUND_REJECTED',
                        'REFUNDABLE_AMOUNT_EXCEEDED');
