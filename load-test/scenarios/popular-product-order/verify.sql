-- 인기 상품 주문 측정 직후 DB에서 성공 주문과 남은 재고를 대조한다.
-- 결제 안 된 주문은 만료 배치가 취소하고 재고를 되돌리므로, k6가 끝나면 바로 실행한다.

SELECT
  m.initial_stock,
  sold.order_count AS success_orders,
  sold.quantity AS sold_quantity,
  s.quantity AS remaining_stock,
  sold.quantity <= m.initial_stock AS sold_within_initial,
  s.quantity >= 0 AS remaining_not_negative,
  sold.quantity + s.quantity = m.initial_stock AS stock_balanced,
  -- 0이 아니면 만료 배치가 이미 돌아 재고가 되돌아간 것이다. 대조 결과를 믿을 수 없다.
  sold.not_init_orders
FROM loadtest_meta m
JOIN tbl_stock s ON s.product_id = m.popular_product_id
CROSS JOIN (
  SELECT
    COUNT(DISTINCT o.id) AS order_count,
    COALESCE(SUM(oi.quantity), 0) AS quantity,
    COUNT(DISTINCT CASE WHEN o.status <> 'INIT' THEN o.id END) AS not_init_orders
  FROM tbl_order_item oi
  JOIN tbl_order o ON o.id = oi.order_id
  JOIN loadtest_meta lm ON oi.product_id = lm.popular_product_id
) sold;
