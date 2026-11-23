-- 회원의 주문 목록을 최신순으로 잘라 읽는 조회(member_id = ? AND id < ? ORDER BY id DESC)가 정렬 없이 인덱스를 타게 한다.
ALTER TABLE `tbl_order`
  ADD INDEX `idx_order_member_id_id` (`member_id`, `id`);
