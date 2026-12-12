-- 환불을 결제사로 보내는 데 필요한 컬럼과 회원 단위 취소 멱등 키를 더한다.
-- 운영 DB에 환불·취소 내역 행이 없어 기존 행을 채우거나 겹치는 행을 검사하지 않는다.

-- 회원 번호는 회원 취소 환불만 채운다. 시스템 환불은 사유 값을 키로 쓰므로 비워 두고, MySQL 유일 제약이
-- NULL끼리 겹친다고 보지 않아 회원 단위 제약에서 빠진다. 시스템 환불의 중복은 결제 단위 제약이 그대로 막는다.
ALTER TABLE `tbl_refund`
  ADD COLUMN `member_id` bigint DEFAULT NULL AFTER `payment_id`,
  -- 결과를 모르는 환불의 다음 행동을 정하는 토스 답의 뜻. 다른 enum 컬럼처럼 길이를 두지 않는다.
  ADD COLUMN `pending_answer` varchar(255) DEFAULT NULL AFTER `review_detail`,
  -- 완료 알림을 보낸 시각. 보내는 데 성공한 뒤 채운다.
  ADD COLUMN `completion_notify_at` datetime(6) DEFAULT NULL AFTER `last_notify_at`,
  -- 이 환불의 결제사 취소가 둘 이상이었는지와 그 모든 거래 키.
  ADD COLUMN `pg_duplicate_cancel` boolean NOT NULL DEFAULT FALSE AFTER `pg_transaction_id`,
  ADD COLUMN `pg_duplicate_detail` varchar(500) DEFAULT NULL AFTER `pg_duplicate_cancel`,
  ADD UNIQUE KEY `uk_refund_member_idempotency` (`member_id`, `idempotency_key`);

-- 그 취소 요청이 품목을 골랐는지. 기본값은 로컬·테스트 DB에 남은 행을 위한 것이고 애플리케이션은 늘 값을 넣는다.
ALTER TABLE `tbl_order_item_cancellation`
  ADD COLUMN `items_selected` boolean NOT NULL DEFAULT TRUE AFTER `quantity`;
