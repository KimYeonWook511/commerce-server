-- 주문 내역 목록이 회원의 보일 만한 결제 시도가 있는 주문 번호를 큰 것부터 나눠 읽는다
-- (member_id = ? AND order_id < ? AND status IN (...) ORDER BY order_id DESC). 세 컬럼이 모두 인덱스에 있어
-- 테이블 행을 읽지 않고 이어 볼 위치부터 필요한 만큼만 거꾸로 훑는다.
ALTER TABLE `tbl_payment`
  ADD INDEX `idx_payment_member_order` (`member_id`, `order_id`, `status`);
