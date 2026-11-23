-- 인기 상품 주문 시나리오(scenarios/popular-product-order.js)의 시드.
-- 측정용 DB를 새로 만들고 앱이 마이그레이션을 끝낸 뒤 한 번 넣는다. 절차는 README의 "인기 상품 주문 측정"을 따른다.

-- 인기 상품의 초기 재고. 주문 시도 수가 이 값을 넘어야 측정 도중 품절이 일어난다.
SET @initial_stock = 10000;

-- GET /products 응답 크기를 회차마다 같게 하려고 조회용 상품 수와 가격을 고정한다.
INSERT INTO tbl_product (name, price, status, created_at, updated_at)
WITH RECURSIVE seq (n) AS (
  SELECT 1
  UNION ALL
  SELECT n + 1 FROM seq WHERE n < 100
)
SELECT CONCAT('조회용 상품 ', n), 10000 + n * 100, 'ON_SALE', NOW(6), NOW(6) FROM seq;

INSERT INTO tbl_stock (product_id, quantity, version, created_at, updated_at)
SELECT id, 100, 0, NOW(6), NOW(6) FROM tbl_product;

-- 워밍업 구간에서 주문 경로를 미리 데우는 상품. 인기 상품과 다른 재고 행을 잠근다.
INSERT INTO tbl_product (name, price, status, created_at, updated_at)
VALUES ('워밍업 상품', 10000, 'ON_SALE', NOW(6), NOW(6));
INSERT INTO tbl_stock (product_id, quantity, version, created_at, updated_at)
VALUES (LAST_INSERT_ID(), 1000000, 0, NOW(6), NOW(6));

INSERT INTO tbl_product (name, price, status, created_at, updated_at)
VALUES ('인기 상품', 10000, 'ON_SALE', NOW(6), NOW(6));
SET @popular_product_id = LAST_INSERT_ID();
INSERT INTO tbl_stock (product_id, quantity, version, created_at, updated_at)
VALUES (@popular_product_id, @initial_stock, 0, NOW(6), NOW(6));

-- 대조 SQL(verify-popular-order.sql)이 초기 재고를 읽는 곳. 측정용 DB에만 만든다.
CREATE TABLE loadtest_meta (
  popular_product_id BIGINT NOT NULL,
  initial_stock INT NOT NULL
);
INSERT INTO loadtest_meta (popular_product_id, initial_stock)
VALUES (@popular_product_id, @initial_stock);

SELECT COUNT(*) AS product_count, @popular_product_id AS popular_product_id, @initial_stock AS initial_stock
FROM tbl_product;
