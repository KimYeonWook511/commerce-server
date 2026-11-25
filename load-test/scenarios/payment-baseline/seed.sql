-- 결제 흐름 시나리오의 시드. load-test/seed/products.sql 다음에 넣는다.
-- 주문을 상품 100개에 고르게 나누므로, 측정 동안 어느 상품도 품절되지 않게 재고를 넉넉히 올린다.
UPDATE tbl_stock SET quantity = 1000000;

SELECT COUNT(*) AS product_count, MIN(quantity) AS min_stock FROM tbl_stock;
