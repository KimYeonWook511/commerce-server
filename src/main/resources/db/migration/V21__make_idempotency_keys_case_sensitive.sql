-- 주문·결제·환불의 멱등 키를 바이트 그대로 비교한다. 테이블 기본 비교 방식은 대소문자·악센트를 무시해
-- 대소문자만 다른 키를 같은 키로 보지만, Redis 키와 Java 비교는 다른 키로 본다. utf8mb4_bin은 끝 공백을
-- 무시하므로 utf8mb4_0900_bin을 쓴다. 타입·길이·NULL 허용·기본값은 지금 정의를 그대로 옮긴다.
--
-- 이 변경은 테이블을 복사하며 그동안 쓰기를 막는다. 운영 배포는 앱을 내린 뒤 새 앱이 기동하며 적용하므로
-- 기다리는 요청이 없다.
ALTER TABLE `tbl_order`
  MODIFY COLUMN `idempotency_key` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin DEFAULT NULL;

ALTER TABLE `tbl_payment`
  MODIFY COLUMN `idempotency_key` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL;

ALTER TABLE `tbl_refund`
  MODIFY COLUMN `idempotency_key` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL;
