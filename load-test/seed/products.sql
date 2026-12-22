-- 모든 시나리오가 함께 쓰는 조회용 상품 시드. 측정용 DB를 새로 만들고 앱이 마이그레이션을 끝낸 뒤 맨 먼저 넣는다.
-- 이름에 영문 대문자가 없어 검색용 이름(search_name)은 이름과 같다.
-- GET /products 응답 크기를 회차마다 같게 하려고 상품 수와 가격을 고정한다.

INSERT INTO tbl_product (name, search_name, price, status, created_at, updated_at)
WITH RECURSIVE seq (n) AS (
  SELECT 1
  UNION ALL
  SELECT n + 1 FROM seq WHERE n < 100
)
SELECT CONCAT('조회용 상품 ', n), CONCAT('조회용 상품 ', n), 10000 + n * 100, 'ON_SALE', NOW(6), NOW(6) FROM seq;

INSERT INTO tbl_stock (product_id, quantity, version, created_at, updated_at)
SELECT id, 100, 0, NOW(6), NOW(6) FROM tbl_product;

SELECT COUNT(*) AS product_count FROM tbl_product;
