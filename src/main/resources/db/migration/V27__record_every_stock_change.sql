-- 재고 변경 이력을 새 모양으로 다시 만든다. 옛 이력에는 바뀐 뒤 재고 수량이 없어 옮길 수 없으므로 지운다.
-- 상품을 바로 가리켜 조회와 재고 멱등 키의 내용 비교를 상품 번호로 한다. 재고 멱등 키는 바이트 그대로 비교해
-- 대소문자만 다른 키를 다른 키로 본다.
DROP TABLE `tbl_stock_history`;

CREATE TABLE `tbl_stock_history` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `product_id` bigint NOT NULL,
  `quantity_change` int NOT NULL,
  `stock_quantity` int NOT NULL,
  `reason` varchar(255) NOT NULL,
  `memo` varchar(100) DEFAULT NULL,
  `operator_member_id` bigint DEFAULT NULL,
  `idempotency_key` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin DEFAULT NULL,
  `order_id` bigint DEFAULT NULL,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_stock_history_operator_idempotency` (`operator_member_id`, `idempotency_key`),
  KEY `idx_stock_history_product_id_id` (`product_id`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 재고 행이 없는 상품에 수량 0인 행을 채운다. 삭제한 상품에도 주문으로 재고가 돌아올 수 있어 함께 채운다.
INSERT INTO `tbl_stock` (`product_id`, `quantity`, `version`, `created_at`, `updated_at`)
SELECT p.`id`, 0, 0, NOW(6), NOW(6)
FROM `tbl_product` p
  LEFT JOIN `tbl_stock` s ON s.`product_id` = p.`id`
WHERE s.`id` IS NULL;
