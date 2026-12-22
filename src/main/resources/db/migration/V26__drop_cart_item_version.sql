-- 겹친 장바구니 변경은 조건을 담은 SQL과 행 잠금으로 막으므로 비교하는 곳이 없는 버전 컬럼을 없앤다.
ALTER TABLE `tbl_cart_item` DROP COLUMN `version`;
