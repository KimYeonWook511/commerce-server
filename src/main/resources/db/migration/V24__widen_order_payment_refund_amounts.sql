-- 주문 금액은 품목마다 단가에 수량을 곱해 더한 값이라 int 상한을 넘을 수 있고, 결제·환불 금액은 그 금액에서
-- 이어진다. 그 금액 컬럼만 bigint로 넓힌다. NULL 허용과 기본값은 그대로이고 기존 값도 그대로 남는다.
-- 상품 가격과 주문 품목 단가는 곱하거나 더하지 않은 저장값이라 int로 둔다.

ALTER TABLE `tbl_order`
  MODIFY COLUMN `total_price` bigint NOT NULL;

ALTER TABLE `tbl_payment`
  MODIFY COLUMN `amount` bigint NOT NULL,
  MODIFY COLUMN `approved_amount` bigint DEFAULT NULL,
  MODIFY COLUMN `refund_opened_amount` bigint NOT NULL DEFAULT 0,
  MODIFY COLUMN `refund_succeeded_amount` bigint NOT NULL DEFAULT 0;

ALTER TABLE `tbl_refund`
  MODIFY COLUMN `amount` bigint NOT NULL;
