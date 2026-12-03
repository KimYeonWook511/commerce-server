-- 네이버페이 행을 지우고 결제 컬럼을 토스페이먼츠에 맞춘다.
--
-- 순서가 있다. 지운 뒤에 바꿔야 64자를 넘는 값이나 옛 enum 값이 남지 않는다.

-- 1. 네이버페이 결제와 딸린 행을 상태와 상관없이 지운다. 운영 데이터가 없는 개발 단계라 모두 테스트
--    데이터이고, 그 결제사 연동 코드도 함께 지워 남겨도 처리할 길이 없다. 딸린 행을 먼저 지운다.
DELETE l FROM `tbl_pg_call_log` l
  JOIN `tbl_payment` p ON p.`id` = l.`payment_id`
WHERE p.`pg` = 'NAVERPAY';

DELETE r FROM `tbl_refund` r
  JOIN `tbl_payment` p ON p.`id` = r.`payment_id`
WHERE p.`pg` = 'NAVERPAY';

DELETE FROM `tbl_payment` WHERE `pg` = 'NAVERPAY';

-- 2. 이름을 뜻에 맞춘다. 우리가 만든 값은 결제 번호, 결제사가 준 값은 결제 키다. 옛 이름 payment_key는
--    결제사 규격에서 결제사가 발급한 값의 이름이라 둘이 뒤바뀌어도 알아보기 어려웠다.
--    결제 키는 결제사 규격상 200자까지다. 클라이언트가 보낸 값을 검증 전에 담으므로 유일 제약과
--    인덱스를 두지 않는다 — 두면 남의 키를 먼저 실어 정당한 승인을 막을 수 있다.
--    승인을 다시 보내지 않아 시도 번호가 오르지 않고, 승인 요청 시각은 한 번만 찍힌다.
--    종결 상세에는 드러난 결제 번호·결제 키와 결제사 오류 문구를 자르지 않고 담는다.
ALTER TABLE `tbl_payment`
  RENAME COLUMN `payment_key` TO `payment_number`,
  RENAME INDEX `uk_payment_payment_key` TO `uk_payment_payment_number`,
  CHANGE COLUMN `pg_payment_id` `pg_payment_key` varchar(200) DEFAULT NULL,
  CHANGE COLUMN `last_requested_at` `approval_requested_at` datetime(6) DEFAULT NULL,
  DROP COLUMN `attempt_seq`,
  MODIFY COLUMN `close_detail` varchar(1000) DEFAULT NULL,
  -- 구매자에게 보이는 거절 사유. 결제사 문구의 최대 길이가 510자다.
  ADD COLUMN `failure_reason` varchar(510) DEFAULT NULL AFTER `close_detail`,
  -- 승인 답이 이유를 밝히지 않은 거절이었나. 다시 확인한 번호·금액이 다를 때 실패로 끝내는 근거다.
  ADD COLUMN `rejected_without_reason` boolean NOT NULL DEFAULT FALSE AFTER `failure_reason`;

-- 3. 받아들이지 않음의 종결 코드 ORDER_NOT_PAYABLE을 ORDER_NOT_INIT로 옮긴다. 결제 API 오류 코드
--    ORDER_NOT_PAYABLE과 이름이 겹쳐, 둘을 같은 뜻으로 읽게 했다. 환불 사유는 그 코드에서 오므로 함께 옮긴다.
UPDATE `tbl_payment` SET `close_code` = 'ORDER_NOT_INIT' WHERE `close_code` = 'ORDER_NOT_PAYABLE';
UPDATE `tbl_refund` SET `reason` = 'ORDER_NOT_INIT' WHERE `reason` = 'ORDER_NOT_PAYABLE';

-- 4. 지운 enum 값과 옮긴 값이 남은 행이 없는지 센다. 남으면 애플리케이션이 그 행을 읽다 실패하므로
--    여기서 마이그레이션을 멈춘다. CHECK 제약이 0이 아닌 개수의 삽입을 거부한다.
CREATE TEMPORARY TABLE `tmp_v18_leftover` (
  `target` varchar(64) NOT NULL,
  `n` bigint NOT NULL,
  CONSTRAINT `chk_v18_leftover_none` CHECK (`n` = 0)
);

INSERT INTO `tmp_v18_leftover` (`target`, `n`)
SELECT 'tbl_payment.pg', COUNT(*) FROM `tbl_payment` WHERE `pg` = 'NAVERPAY';

INSERT INTO `tmp_v18_leftover` (`target`, `n`)
SELECT 'tbl_payment.close_code', COUNT(*) FROM `tbl_payment`
WHERE `close_code` IN ('PG_UNAVAILABLE', 'UNCONFIRMED_CLOSED', 'SESSION_TIMEOUT', 'ORDER_NOT_PAYABLE');

INSERT INTO `tmp_v18_leftover` (`target`, `n`)
SELECT 'tbl_refund.reason', COUNT(*) FROM `tbl_refund` WHERE `reason` = 'ORDER_NOT_PAYABLE';

DROP TEMPORARY TABLE `tmp_v18_leftover`;
