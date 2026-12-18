-- 주문 경로와 진행 중 자리를 더한다.
--
-- 기존 주문은 만들 때 이미 장바구니에서 뺐으므로 주문 경로를 DIRECT로 채운다. 기본값은 채운 뒤 지워, 코드가
-- 값을 빠뜨리면 NOT NULL 위반으로 드러나게 한다.
ALTER TABLE `tbl_order`
  ADD COLUMN `order_source` varchar(255) NOT NULL DEFAULT 'DIRECT',
  ADD COLUMN `in_progress_member_id` bigint DEFAULT NULL;

ALTER TABLE `tbl_order`
  ALTER COLUMN `order_source` DROP DEFAULT;

-- 회원마다 가장 최근(id가 가장 큰) 결제 전 주문만 자리를 쥔다. 한 회원에게 결제 전 주문이 여럿이어도 유일
-- 제약을 걸 수 있고, 자리 없이 남은 결제 전 주문은 만료 배치가 정리한다.
UPDATE `tbl_order` o
  JOIN (
    SELECT MAX(`id`) AS `id`
    FROM `tbl_order`
    WHERE `status` = 'INIT'
    GROUP BY `member_id`
  ) latest ON o.`id` = latest.`id`
SET o.`in_progress_member_id` = o.`member_id`;

ALTER TABLE `tbl_order`
  ADD UNIQUE KEY `uk_order_in_progress_member` (`in_progress_member_id`);
