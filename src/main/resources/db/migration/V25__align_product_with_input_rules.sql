-- 상품 이름·설명·대표 사진 주소의 입력 제약이 생기기 전에 등록한 상품을 그 제약에 맞추고, 검색용 이름 컬럼을 더한다.
-- 글자 수는 UTF-16 코드 단위로 센다. MySQL의 CHAR_LENGTH와 LEFT는 코드 포인트로 세므로 utf16le 바이트 수의 절반을 쓴다.
-- 1~4는 삭제한 상품을 포함한 모든 행에 한다. 주문 내역이 삭제한 상품의 이름도 보여 주고, 6에서 컬럼을 줄이려면 모든 행이 맞아야 한다.

-- 1. 상품 이름과 대표 사진 주소의 앞뒤 U+0020을 뗀다.
UPDATE `tbl_product`
SET `name` = TRIM(' ' FROM `name`),
    `image_url` = TRIM(' ' FROM `image_url`);

-- 2. 상한을 넘는 이름과 설명을 그 길이에서 자른다. 자른 이름 끝에 남은 공백은 다시 뗀다.
UPDATE `tbl_product`
SET `name` = TRIM(' ' FROM LEFT(`name`, 50))
WHERE LENGTH(CONVERT(`name` USING utf16le)) / 2 > 50;

UPDATE `tbl_product`
SET `description` = LEFT(`description`, 2000)
WHERE LENGTH(CONVERT(`description` USING utf16le)) / 2 > 2000;

-- 3. 빈 문자열이거나 U+0020뿐인 설명과 대표 사진 주소를 비운다. 2 뒤에 해서 잘라서 공백만 남은 설명도 비운다.
--    비교 규칙이 무시하는 글자를 빈 값으로 보지 않도록 글자 수로 판정한다.
UPDATE `tbl_product`
SET `description` = NULL
WHERE `description` IS NOT NULL AND CHAR_LENGTH(TRIM(' ' FROM `description`)) = 0;

UPDATE `tbl_product`
SET `image_url` = NULL
WHERE `image_url` IS NOT NULL AND CHAR_LENGTH(TRIM(' ' FROM `image_url`)) = 0;

-- 4. https://로 시작하지 않거나 500자를 넘는 대표 사진 주소를 비운다. 대문자 HTTPS://는 받지 않도록 바이트로 비교한다.
UPDATE `tbl_product`
SET `image_url` = NULL
WHERE `image_url` IS NOT NULL
  AND (CAST(LEFT(`image_url`, 8) AS BINARY) <> CAST('https://' AS BINARY)
    OR LENGTH(CONVERT(`image_url` USING utf16le)) / 2 > 500);

-- 5. 고칠 수 없는 삭제하지 않은 상품은 삭제한 상품으로 만든다. 운영자가 정하지 않은 가격으로 팔리지 않도록 가격과 이름은 그대로 둔다.
UPDATE `tbl_product`
SET `deleted_at` = NOW(6)
WHERE `deleted_at` IS NULL
  AND (`price` < 1
    OR `price` > 10000000
    OR CHAR_LENGTH(`name`) = 0
    OR LENGTH(CONVERT(`name` USING utf16le)) / 2 > 50
    OR LENGTH(CONVERT(`description` USING utf16le)) / 2 > 2000);

-- 6. 컬럼 길이를 글자 수 상한에 맞추고 검색용 이름을 더한다.
--    검색용 이름은 영문 대소문자만 같게 보고 나머지 글자는 그대로 비교하도록 바이트 비교 규칙을 쓴다.
--    LOWER는 영문 밖의 대문자도 바꾸므로 A~Z 26글자만 REPLACE로 바꾼다.
ALTER TABLE `tbl_product`
  MODIFY COLUMN `name` varchar(50) NOT NULL,
  MODIFY COLUMN `description` varchar(2000) DEFAULT NULL,
  MODIFY COLUMN `image_url` varchar(500) DEFAULT NULL,
  ADD COLUMN `search_name` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL AFTER `name`;

UPDATE `tbl_product`
SET `search_name` =
  REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(
  REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(
    `name` COLLATE utf8mb4_bin,
    'A', 'a'),
    'B', 'b'),
    'C', 'c'),
    'D', 'd'),
    'E', 'e'),
    'F', 'f'),
    'G', 'g'),
    'H', 'h'),
    'I', 'i'),
    'J', 'j'),
    'K', 'k'),
    'L', 'l'),
    'M', 'm'),
    'N', 'n'),
    'O', 'o'),
    'P', 'p'),
    'Q', 'q'),
    'R', 'r'),
    'S', 's'),
    'T', 't'),
    'U', 'u'),
    'V', 'v'),
    'W', 'w'),
    'X', 'x'),
    'Y', 'y'),
    'Z', 'z');

ALTER TABLE `tbl_product`
  MODIFY COLUMN `search_name` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL;
