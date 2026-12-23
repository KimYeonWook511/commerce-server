-- 인기 상품 주문 시나리오의 시드. load-test/seed/products.sql 다음에 넣는다.

-- 인기 상품의 초기 재고. 기본값은 측정 동안 품절되지 않게 주문 수(약 5만 4천 건)보다 넉넉히 둔 값이다.
-- 품절 측정(SOLD_OUT=1)은 기준 구간 도중에 품절되도록 9,000으로 넣는다. run.sh가 -e SOLD_OUT=1을 @SOLD_OUT으로 넘긴다.
SET @initial_stock = COALESCE(@initial_stock, IF(@SOLD_OUT = '1', 9000, 100000));

-- 워밍업 구간에서 주문 경로를 미리 데우는 상품. 인기 상품과 다른 재고 행을 잠근다.
INSERT INTO tbl_product (name, search_name, price, status, created_at, updated_at)
VALUES ('워밍업 상품', '워밍업 상품', 10000, 'ON_SALE', NOW(6), NOW(6));
INSERT INTO tbl_stock (product_id, quantity, version, created_at, updated_at)
VALUES (LAST_INSERT_ID(), 1000000, 0, NOW(6), NOW(6));

INSERT INTO tbl_product (name, search_name, price, status, created_at, updated_at)
VALUES ('인기 상품', '인기 상품', 10000, 'ON_SALE', NOW(6), NOW(6));
SET @popular_product_id = LAST_INSERT_ID();
INSERT INTO tbl_stock (product_id, quantity, version, created_at, updated_at)
VALUES (@popular_product_id, @initial_stock, 0, NOW(6), NOW(6));

-- 대조 SQL(verify.sql)이 초기 재고를 읽는 곳. 측정용 DB에만 만든다.
CREATE TABLE loadtest_meta (
  popular_product_id BIGINT NOT NULL,
  initial_stock INT NOT NULL
);
INSERT INTO loadtest_meta (popular_product_id, initial_stock)
VALUES (@popular_product_id, @initial_stock);

-- 주문을 넣을 때 진행 중 자리를 비운다. 측정용 DB에만 만든다.
-- 회원 1,000명이 돌아가며 주문하므로, 자리를 두면 결제 안 한 주문이 남은 회원의 두 번째 주문이 거부된다.
CREATE TRIGGER loadtest_clear_in_progress_slot
BEFORE INSERT ON tbl_order
FOR EACH ROW
SET NEW.in_progress_member_id = NULL;

SELECT COUNT(*) AS product_count, @popular_product_id AS popular_product_id, @initial_stock AS initial_stock
FROM tbl_product;
