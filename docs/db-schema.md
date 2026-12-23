# DB 스키마

이 문서는 테이블·컬럼·제약의 의도를 설명하는 reference다. 실제 DDL의 단일 출처는 Flyway 마이그레이션 스크립트(`src/main/resources/db/migration/V*__*.sql`)다. 이 문서는 스키마를 복제하지 않고, "이 테이블·컬럼이 무엇인지"와 관련 결정을 가리킨다.

마이그레이션 관리 규칙(Flyway, `ddl-auto: validate`, enum·unique 컬럼 매핑 등)은 `docs/conventions/persistence.md`를 따른다.

## 마이그레이션 이력

주요 스키마 변경 이력만 남긴다. 마이그레이션 운영 규칙 자체는 `docs/conventions/persistence.md`에 있다.

- **cross-aggregate ID 참조 결정(→ PR#166)의 후속 트랙 FK 정비**: `V4__drop_cross_aggregate_fk_constraints.sql` 으로 cross-aggregate FK 5건을 일괄 제거했다 (2026-06-03). UNIQUE 제약 (`uk_stock_product_id`, `uk_payment_order_id`) 과 same-aggregate FK (`fk_order_item_order_id`) 는 유지한다. 세부 결정은 `docs/tasks/cross-aggregate-fk-cleanup/adr.md` 참조.
- **결제 시점 가격 snapshot**: `V5__add_order_item_unit_price.sql` 으로 `tbl_order_item.unit_price INT NOT NULL` 컬럼을 신설했다 (2026-06-03). 기존 row 는 `tbl_product.price` JOIN backfill 후 NOT NULL 전환. 세부 결정은 `docs/tasks/order-item-price-snapshot/adr.md` 참조.
- **결제 도메인 재설계**: `V6__redesign_payment_to_reservation_and_attempt.sql` 으로 (1) 기존 `tbl_payment` (성공 1:1) DROP, (2) `tbl_payment_attempt` → `tbl_payment` RENAME + 컬럼 정리 (order_id 신규, approved_order_key 신규, pg_payment_id NOT NULL 복원), (3) `tbl_payment_reservation` CREATE, (4) `tbl_order.merchant_pay_key` + `uk_order_merchant_pay_key` DROP. 세부 결정은 `docs/tasks/payment-order-redesign/db-schema.md` 참조 (→ PR#205).
- **결제·환불 모델 재구성**: 결제 예약 테이블을 없애고 결제 행이 그 역할을 흡수했으며, 환불이 독립 테이블로 갈라지고 결제사 호출 기록 테이블이 생겼다 (2026-08-16, → PR#305). 스크립트를 셋으로 나눈 것은 옛 모델과 새 모델이 한동안 나란히 살아야 하는데 둘 다 `tbl_payment` 이름에 매핑되면 시작 시 매핑 검증에서 실패하기 때문이다.
  - `V11__rename_legacy_payment_tables.sql` — `tbl_payment` → `tbl_legacy_payment`, `tbl_payment_reservation` → `tbl_legacy_payment_reservation` RENAME. 데이터는 그대로 남아 legacy 경로가 계속 동작한다.
  - `V12__create_payment_and_refund.sql` — `tbl_payment`(재구성) · `tbl_refund` · `tbl_pg_call_log` CREATE.
  - `V13__drop_legacy_payment_tables.sql` — legacy 두 테이블 DROP. **파괴적 마이그레이션**이며 옛 결제·예약 데이터는 이관하지 않고 폐기한다 (운영 데이터 없음 전제).
- **결제 환불 금액 분할**: `V15__split_payment_refund_amounts.sql` 으로 `tbl_payment.total_refunded_amount` 를 `refund_opened_amount` 로 옮기고 `refund_succeeded_amount INT NOT NULL DEFAULT 0` 을 신설한 뒤, 결제마다 그 결제에서 성공한 환불 금액의 합으로 채웠다 (2026-09-03). 옛 이름 하나에 "돌려주기로 했는데 아직 안 나간 돈"과 "실제로 돌아간 돈"이 섞여 있어 결제사에 남은 잔액을 물을 수단이 없었다.
- **부분취소 도입**: `V16__add_order_item_cancellation.sql` 으로 `tbl_order_item.cancelled_quantity INT NOT NULL DEFAULT 0` 컬럼과 `tbl_order_item_cancellation` 테이블을 신설했다 (2026-09-05, → PR#340). 되메움은 하지 않는다 — 이 작업 이전에 전액취소된 주문의 행도 취소수량 0으로 남는다. 그 주문은 이미 취소 상태라 새 취소 경로가 닿지 않는다.
- **결제사를 토스페이먼츠로 전환**: `V18__switch_payment_to_tosspayments.sql` 으로 네이버페이 결제와 그 환불·호출 기록을 상태와 상관없이 지우고, `tbl_payment` 컬럼을 토스 결제에 맞췄다 (2026-12-03, → PR#437). 운영 데이터가 없는 개발 단계라 네이버페이 행은 모두 테스트 데이터였고, 지운 행은 되살릴 수 없다. 지운 enum 값이 남은 행이 있으면 마이그레이션이 실패하도록 끝에서 센다 — `n = 0` CHECK 제약을 건 임시 테이블에 개수를 넣는다.
- **환불을 결제사로 보내기**: `V19__add_refund_member_key_and_pg_cancel_columns.sql` 으로 `tbl_refund` 에 `member_id`·`pending_answer`·`completion_notify_at`·`pg_duplicate_cancel`·`pg_duplicate_detail` 컬럼과 `uk_refund_member_idempotency` 를, `tbl_order_item_cancellation` 에 `items_selected` 를 더했다 (2026-12-11). 운영 DB에 환불·취소 내역 행이 없어 기존 행을 채우지 않는다. `review_code` 의 enum 값도 바뀌었지만 문자열 컬럼이라 DDL은 그대로다.
- **운영자 환불**: `V20__add_refund_retry_columns.sql` 으로 `tbl_refund` 에 `reject_reason`·`retry_started_at` 컬럼과 `idx_refund_status_created` 를 더했다 (2026-12-17). 이미 `MANUAL_REVIEW` 이고 까닭이 토스 문서에 있는 오류 코드의 답에서 온 행은 `pending_answer` 를 채운다 — 취소될 수 없다는 답(`CANCEL_DEADLINE_EXPIRED`·`CANCEL_NOT_ALLOWED`·`PG_REFUND_REJECTED`)은 `REJECTED`, `REFUNDABLE_AMOUNT_EXCEEDED` 는 `CLAIMED_CANCELED` 다. 넘길 때 지워진 이 값이 없으면 운영자 환불이 같은 키로 보내 같은 오류만 돌려받는다. `UNSETTLED_TOO_LONG` 행과 `reject_reason` 은 넘기기 전의 값을 알 수 없어 비운다. 이런 행은 운영 DB에 없다.
- **멱등 키를 바이트 그대로 비교**: `V21__make_idempotency_keys_case_sensitive.sql` 으로 `tbl_order`·`tbl_payment`·`tbl_refund` 의 `idempotency_key` 비교 방식을 `utf8mb4_0900_bin` 으로 바꿨다 (2026-12-18). 테이블 기본값 `utf8mb4_0900_ai_ci` 는 대소문자·악센트를 무시해, 바이트 그대로 비교하는 Redis 처리 중 표시·Java 비교와 어긋났다. `utf8mb4_bin` 은 끝 공백을 무시해 쓰지 않았다. 바이트 비교가 더 잘게 가르므로 기존 행이 새로 겹치지 않는다.
- **주문 경로와 진행 중 자리**: `V22__add_order_source_and_in_progress_slot.sql` 으로 `tbl_order` 에 `order_source`·`in_progress_member_id` 컬럼과 `uk_order_in_progress_member` 를 더했다 (2026-12-19). 기존 주문은 만들 때 이미 장바구니에서 뺐으므로 `order_source` 를 `DIRECT` 로 채운 뒤 기본값을 지웠다. 코드가 값을 빠뜨리면 `NOT NULL` 위반으로 드러난다. `in_progress_member_id` 는 회원마다 가장 최근(id가 가장 큰) `INIT` 주문에만 채워, 한 회원에게 `INIT` 주문이 여럿이어도 유일 제약을 걸 수 있다. 자리 없이 남은 `INIT` 주문은 만료 배치가 정리한다.
- **주문 내역의 결제 시도 인덱스**: `V23__add_payment_member_order_index.sql` 으로 `tbl_payment` 에 `idx_payment_member_order` 를 더했다 (2026-12-19). 컬럼과 행은 바뀌지 않는다.
- **금액 컬럼 64비트**: `V24__widen_order_payment_refund_amounts.sql` 으로 `tbl_order.total_price`, `tbl_payment` 의 `amount`·`approved_amount`·`refund_opened_amount`·`refund_succeeded_amount`, `tbl_refund.amount` 를 `BIGINT` 로 넓혔다 (2026-12-20). 주문 금액은 단가에 수량을 곱해 더한 값이라 int 상한을 넘을 수 있고 결제·환불 금액은 그 금액에서 이어진다. NULL 허용·기본값과 기존 값은 그대로다. 곱하거나 더하지 않는 상품 가격과 주문 품목 단가는 `INT` 로 둔다.
- **상품 입력 제약과 검색용 이름**: `V25__align_product_with_input_rules.sql` 으로 `tbl_product` 의 `name`·`description`·`image_url` 길이를 입력 제약의 글자 수 상한에 맞추고 `search_name` 을 더했다 (2026-12-22). 그 전에 등록한 행은 삭제한 상품까지 제약에 맞춘다 — 이름과 대표 사진 주소의 앞뒤 공백(U+0020)을 떼고, 상한을 넘는 이름·설명을 자르고, 빈 값이나 공백뿐인 설명·대표 사진 주소와 소문자 `https://`로 시작하지 않거나 500자를 넘는 대표 사진 주소를 `NULL` 로 비운다. 그래도 가격이 1~10,000,000 밖이거나 이름이 비었거나 글자 수 상한을 넘는 삭제하지 않은 상품은 가격과 이름을 그대로 두고 `deleted_at` 을 채워 삭제한 상품으로 만든다. 운영자가 정하지 않은 가격으로 팔리지 않게 하려는 것이다. 글자 수는 서버와 같게 UTF-16 코드 단위로 세려고 `LENGTH(CONVERT(… USING utf16le)) / 2` 를 쓴다. 운영 DB에는 고칠 행이 없다.
- **장바구니 버전 컬럼 삭제**: `V26__drop_cart_item_version.sql` 으로 `tbl_cart_item.version` 을 지웠다 (2026-12-23). 겹친 장바구니 변경은 조건을 담은 SQL과 행 잠금으로 막아 버전을 비교하는 곳이 없다. 다른 컬럼과 행은 그대로다.
- **재고 변경 이력 재구성**: `V27__record_every_stock_change.sql` 으로 `tbl_stock_history` 를 지우고 다시 만들었다 (2026-12-23). **파괴적 마이그레이션**이다. 옛 이력에는 바뀐 뒤 재고 수량이 없어 옮길 수 없다. 재고 행이 없는 상품에는 삭제한 상품까지 수량 0인 행을 채웠다. 삭제한 상품에도 주문으로 재고가 돌아올 수 있기 때문이다.
- **환불 첫 상태 이름 교정**: `V14__rename_refund_requested_status.sql` 으로 `tbl_refund.status` 의 `REQUESTED` 를 `READY` 로 옮겼다 (2026-08-31). 옛 이름은 결제사에 이미 요청했다는 뜻으로 읽혀 아직 안 나간 환불을 나간 것으로 오해하게 했다.

## 네이밍 규칙

- 테이블명: `tbl_<domain>`
- 일반 인덱스: `idx_<target>_<columns>`
- 유니크 키/유니크 인덱스: `uk_<target>_<columns>`
- 외래 키: `fk_<source_table>_<source_columns>`

예시:
- `tbl_member`
- `tbl_refund`
- `idx_outbox_event_type_status_next_retry_id`
- `uk_payment_active_order_key`

## 작성 형식

각 테이블은 아래 형식으로 기술한다. 컬럼의 "왜"(설계 결정)는 이 문서에 길게 적지 않고 관련 ADR을 가리킨다(→ PR#\<번호\>).

```
### `tbl_<domain>`

COLUMNS:
- `id (PK)`
- `<column> (<제약>)`

INDEX:
- `<index>`

비고:
- <테이블/컬럼의 의도 한 줄> (→ PR#<번호>)
```

## 테이블 요약

### `tbl_member`

COLUMNS:
- `id (PK)`
- `email (UNIQUE)`
- `password`
- `username`
- `role`

INDEX:
- `email (UNIQUE)`

비고:
- `email`·`username`은 앞뒤 공백을 뗀 값이고, `email`은 ASCII 대문자를 소문자로 바꾼 값이다. 같은 이메일의 동시 가입은 `uk_member_email`이 하나만 남긴다 (→ PR#439)

### `tbl_product`

COLUMNS:
- `id (PK)`
- `name VARCHAR(50) NOT NULL` (V25)
- `search_name VARCHAR(50) NOT NULL` — 검색용 이름. 비교 방식 `utf8mb4_bin` (V25)
- `price`
- `description VARCHAR(2000) NULL` (V25)
- `image_url VARCHAR(500) NULL` (V25)
- `status`
- `deleted_at`

INDEX:
- 없음

비고:
- `name`·`image_url`은 앞뒤 공백을 뗀 값이고, 값이 없는 `description`·`image_url`은 `NULL`이다.
- `search_name`은 `name`에서 영문 대문자 A~Z만 소문자로 바꾼 값이고, 상품 이름 검색이 이 컬럼을 `LIKE '%…%'`로 비교한다. 테이블 기본 비교 방식 `utf8mb4_0900_ai_ci`는 악센트·전각·대소문자를 같은 글자로 봐 검색 결과가 넓어지므로 이 컬럼만 바이트 비교다.
- 상품 이름 검색은 앞에 `%`가 붙어 인덱스를 타지 못하므로 인덱스를 두지 않는다.

### `tbl_stock`

COLUMNS:
- `id (PK)`
- `version`
- `product_id (UNIQUE)`
- `quantity`

INDEX:
- `product_id (UNIQUE)`

비고:
- `product_id` 는 FK 제약을 두지 않는다. `fk_stock_product_id` 가 V4 migration 으로 제거됐다 (→ PR#166 후속 트랙). `uk_stock_product_id` UNIQUE 제약은 Stock 1:1 Product 도메인 invariant 로 유지된다.
- 상품을 등록할 때 수량 0으로 함께 만든다.

### `tbl_stock_history`

재고 변경 하나가 한 행이다. 만든 뒤 바꾸지 않는다.

COLUMNS:
- `id (PK)`
- `product_id`
- `quantity_change` — 늘면 양수, 줄면 음수
- `stock_quantity` — 바뀐 뒤 재고 수량
- `reason`
- `memo VARCHAR(100) NULL` — 운영자가 적은 메모
- `operator_member_id NULL` — 바꾼 운영자. 주문으로 바뀌었으면 `NULL`
- `idempotency_key VARCHAR(64) NULL` — 운영자의 재고 멱등 키. 비교 방식 `utf8mb4_0900_bin`
- `order_id NULL` — 재고를 바꾼 주문. 운영자가 바꿨으면 `NULL`
- `created_at`
- `updated_at`

INDEX:
- `uk_stock_history_operator_idempotency (operator_member_id, idempotency_key) UNIQUE` — 운영자의 재고 멱등 키 하나를 재고 변경 하나에만 묶는다
- `idx_stock_history_product_id_id (product_id, id)` — 상품별 이력을 나중 것부터 나눠 읽는다

비고:
- 같은 상품의 이력은 재고 행을 잠근 채 저장되므로 `id` 순서가 처리된 차례다. `created_at` 은 같을 수 있어 순서로 쓰지 않는다.
- 주문으로 바뀐 행은 `operator_member_id` 와 `idempotency_key` 가 `NULL` 이라 유일 제약에 걸리지 않는다.
- `product_id`·`operator_member_id`·`order_id` 는 FK 제약을 두지 않는다.

### `tbl_order`

COLUMNS:
- `id (PK)`
- `version`
- `member_id`
- `total_price BIGINT` (V24)
- `status`
- `idempotency_key (NULL 허용)` — 비교 방식 `utf8mb4_0900_bin` (V21)
- `order_source` — 주문 경로(`CART`·`DIRECT`). 만든 뒤 바뀌지 않는다 (V22)
- `in_progress_member_id (NULL 허용)` — 진행 중 자리. 결제 전 주문이 회원 번호를 쥐고, 결제 완료나 결제 전 취소로 결제 전을 떠나면 NULL이 된다 (V22)

INDEX:
- `uk_order_member_idempotency (member_id, idempotency_key) UNIQUE`
- `uk_order_in_progress_member (in_progress_member_id) UNIQUE` — 회원마다 진행 중 자리를 한 주문만 쥔다. 주문 생성의 진행 중 판정과 진행 중인 주문 조회가 이 인덱스로 읽는다
- `idx_order_member_id_id (member_id, id)` — 회원 주문 목록을 최신순으로 잘라 읽는다

비고:
- `member_id` 는 FK 제약을 두지 않는다. `fk_order_member_id` 가 V4 migration 으로 제거됐다 (→ PR#166 후속 트랙).
- `idempotency_key`는 기존 데이터 및 멱등성 없는 경로와의 호환을 위해 NULL 허용. MySQL에서 NULL 값은 unique 제약 대상에서 제외된다.
- `merchant_pay_key` 컬럼과 `uk_order_merchant_pay_key` 는 V6 migration 으로 제거됐다 (→ PR#205). Order 는 결제 식별자를 모른다 — 결제 식별자는 `tbl_payment` 가 갖는다.
- 두 유일 제약의 위반은 persistence adapter가 `DuplicateOrderAttemptException` 으로 옮기고, 주문 생성이 처음부터 다시 판정한다. 자리를 비우는 것은 `Order` 의 전이 메서드뿐이다.

### `tbl_order_item`

COLUMNS:
- `id (PK)`
- `order_id (FK -> tbl_order.id)`
- `product_id`
- `quantity`
- `unit_price INT NOT NULL`
- `cancelled_quantity INT NOT NULL DEFAULT 0` (V16 신설)

INDEX:
- 없음

비고:
- `cancelled_quantity` 는 지금까지 취소된 수량의 누계다. 잔여수량(`quantity - cancelled_quantity`)은 저장하지 않고 계산해 답한다 — 저장하면 원본과 갈라질 자리가 생긴다.
- 상한(`cancelled_quantity <= quantity`)을 DB 제약으로 두지 않는다. 도메인이 지키며, 제약으로 옮기면 그 위반이 정상 흐름에서 안전망으로 터진다.
- `product_id` 는 FK 제약을 두지 않는다. `fk_order_item_product_id` 가 V4 migration 으로 제거됐다 (→ PR#166 후속 트랙). 동명 KEY index (`KEY fk_order_item_product_id (product_id)`) 는 조회 보조용으로 유지된다.
- `order_id (FK -> tbl_order.id)` 는 same-aggregate FK 로 유지된다. cross-aggregate ID 참조 결정(→ PR#166)의 적용 범위 밖 (Order ↔ OrderItem 은 같은 aggregate).
- `unit_price` 는 V5 migration 으로 신설된 결제 시점 가격 snapshot 컬럼이다. Product.price 변동 후에도 결제 시점 단가가 보존된다. 세부 결정은 `docs/tasks/order-item-price-snapshot/adr.md` 참조.

### `tbl_order_item_cancellation` (신설 — V16)

취소 한 번이 어느 품목 몇 개였는지를 남긴다. 주문 품목의 취소수량은 누계로만 쌓여 어느 요청이 얼마를 취소했는지 알 수 없고, 금액에서 역산하면 단가가 같은 조합을 구분하지 못한다. 환불이 자동으로 끝나지 않을 때 사람이 이어받는 근거가 이 표다.

COLUMNS:
- `id (PK)`
- `order_item_id (FK -> tbl_order_item.id)`
- `refund_id`
- `quantity`
- `items_selected BOOLEAN NOT NULL DEFAULT TRUE` — 그 취소 요청이 품목을 골랐는지. 같은 취소 멱등 키로 다시 온 요청을 대조할 때 품목을 고르지 않은 요청과 남은 품목을 모두 고른 요청을 가른다. 한 환불의 줄은 모두 같은 값이다. 기본값은 로컬·테스트 DB에 남은 행을 위한 것이고 애플리케이션은 늘 값을 넣는다 (V19)
- `created_at`
- `updated_at`

INDEX:
- `uk_order_item_cancellation_refund_item (refund_id, order_item_id) UNIQUE`
- `idx_order_item_cancellation_refund (refund_id)`

비고:
- **소속은 order aggregate다.** 주문 품목의 자식이며 환불을 루트 식별자로만 가리킨다. 환불 쪽에 두면 그 행이 주문 품목 식별자를 갖는데, 그것은 루트가 아니라 order aggregate 내부 엔티티의 식별자라 cross-aggregate 참조 결정(→ PR#166)과 어긋난다.
- `refund_id` 에 FK 제약을 두지 않는다 (cross-aggregate). `order_item_id` 는 same-aggregate 라 FK 를 건다.
- 유일 제약은 환불 하나 안에서 품목당 한 줄을 강제한다. 한 요청에 같은 품목이 여러 줄로 오는 것은 주문이 취소 줄을 검사할 때 거부하므로, 이 제약은 그 거부가 빠졌을 때의 안전망이다.

### `tbl_cart_item`

COLUMNS:
- `id (PK)`
- `member_id`
- `product_id`
- `quantity`
- `created_at`
- `updated_at`

INDEX:
- `uk_cart_item_member_product (member_id, product_id) UNIQUE`

비고:
- `member_id`, `product_id`는 FK 제약을 두지 않는다. cart 도메인은 다른 aggregate를 `Long` ID로만 참조한다.
- `(member_id, product_id)` UNIQUE 복합 인덱스가 같은 회원의 같은 상품 중복 row를 차단하고, 회원의 장바구니 조회·상품 수 세기·수량 변경에도 쓰인다. 여러 상품 삭제와 결제 완료의 빼기는 힌트로 이 인덱스를 써서 상품 번호 순으로 잠근다. 별도의 단독 `member_id` 인덱스는 두지 않는다(복합 인덱스 prefix가 동일 커버).
- `created_at`은 그 상품을 처음 담은 때다. 다시 담아도 바뀌지 않고, 조회 순서가 이 값을 따른다.
- 상품마다 수량 1~99, 회원마다 상품 20개까지는 DB 제약이 아니라 `CartRules`의 검사와 담기 SQL의 조건으로 지킨다. 상품 수 상한은 담기 트랜잭션이 `REPEATABLE READ`여야 지켜진다.

### `tbl_payment` (V12 재구성)

결제 시도 원장. 결제창을 띄우기 전에 행이 먼저 생기고, 그 행이 승인 결과까지 담는다. 옛 예약 테이블(`tbl_payment_reservation`)이 하던 일 — 결제창 준비물 보관과 신원 확인 — 을 이 테이블이 흡수했다 (→ PR#305).

COLUMNS:
- `id (PK)`
- `order_id BIGINT NOT NULL` — 소속 Order PK 값. FK 제약 없음 (참조용 값)
- `member_id BIGINT NOT NULL` — 소유 회원. 승인 요청의 신원 확인용
- `payment_number VARCHAR(64) NOT NULL` — 우리가 발급하는 결제 번호. 시도마다 새로 발급하고, 결제사 승인의 주문 번호이자 승인 멱등키로 보낸다 (V18에서 `payment_key` 이름을 바꿨다)
- `idempotency_key VARCHAR(64) NOT NULL` — 결제 시작 멱등키. 밖에서 받은 값. 비교 방식 `utf8mb4_0900_bin` (V21)
- `pg_payment_key VARCHAR(200) NULL` — 결제창 인증 뒤 결제사가 준 결제 키. 승인 요청 때 채워지므로 NULL 허용. 다시 확인은 이 값으로 결제사에 조회한다 (V18에서 `pg_payment_id`를 바꿨다)
- `pg_transaction_id VARCHAR(64) NULL` — 결제사 거래 번호. 정산 대조·문의 조사용이며 판정에는 쓰지 않는다
- `amount BIGINT NOT NULL` — 결제 시작 시점 주문 금액의 사본
- `approved_amount BIGINT NULL` — 결제사가 승인한 금액. 환불 한도 계산의 기준
- `refund_opened_amount BIGINT NOT NULL DEFAULT 0` — 이 결제에 열린 모든 환불 금액의 합. 성공한 것도 실패한 것도 들어 있으며 한도 판정이 읽는 유일한 값
- `refund_succeeded_amount BIGINT NOT NULL DEFAULT 0` — 그중 결제사 응답으로 성공이 확정된 몫의 합. 실제로 나간 돈과 어긋날 수 있고 그 방향이 하나가 아니라, 읽는 쪽이 한쪽을 가정하면 안 된다
- `pg VARCHAR NOT NULL` — enum. 어느 결제사인가
- `status VARCHAR NOT NULL` — enum. `READY` / `IN_PROGRESS` / `UNKNOWN` / `SUCCEEDED` / `FAILED` / `REJECTED` / `EXPIRED`
- `active_order_key BIGINT NULL` — 활성 슬롯. 살아 있으면 `order_id`, 종결되면 NULL (NULL 트릭)
- `close_code VARCHAR NULL` — enum. `FAILED`·`REJECTED`·`EXPIRED` 일 때만 채우는 종결 코드
- `close_detail VARCHAR(1000) NULL` — 종결 근거. 드러난 결제 번호·결제 키, 결제사 오류 코드와 문구를 자르지 않고 담는다. 조사용이며 분기에 쓰지 않는다
- `failure_reason VARCHAR(510) NULL` — 구매자에게 보이는 거절 사유. 결제사 문구의 최대 길이가 510자다
- `rejected_without_reason BOOLEAN NOT NULL DEFAULT FALSE` — 마지막으로 반영한 승인 답이 이유를 밝히지 않은 거절이었나. 다시 확인한 답의 번호·금액이 다를 때 실패로 끝내는 근거다
- `approval_requested_at DATETIME(6) NULL` — 승인 요청으로 `IN_PROGRESS`가 된 시각. 한 번만 찍어 승인을 다시 보내도 바뀌지 않는다. 다시 확인의 유예, 승인을 다시 보내는 10분, 운영자에게 알리는 1시간을 이 시각부터 잰다
- `last_reconcile_at DATETIME(6) NULL` — 마지막으로 대사가 이 건을 집은 시각. 확정 여부와 무관하게 남긴다
- `last_notify_at DATETIME(6) NULL` — 마지막으로 운영자에게 알린 시각. 통지를 보낸 뒤에 찍는다
- `reconcile_count INT NOT NULL DEFAULT 0` — 대사가 이 건을 몇 번 집었나. 다시 집는 간격을 고르는 값
- `created_at DATETIME(6) NOT NULL`
- `updated_at DATETIME(6) NOT NULL`
- `version BIGINT NOT NULL` — `@Version` 낙관적 락

INDEX:
- `uk_payment_payment_number (payment_number) UNIQUE` — 결제 번호 유일 보장이자 승인 요청·결제 상태 조회 경로
- `uk_payment_member_idempotency (member_id, idempotency_key) UNIQUE` — 같은 결제 시작 요청이 두 번 오는 것을 차단. 유일 범위가 회원인 것은 주문 생성과 같다
- `uk_payment_active_order_key (active_order_key) UNIQUE` — **한 주문에 활성 결제 하나**. 같은 주문에 결제가 동시에 둘 살아 있는 것을 막아 이중결제를 차단한다 (NULL 트릭)
- `idx_payment_order (order_id)` — 주문별 시도 조회
- `idx_payment_member_order (member_id, order_id, status)` — 주문 내역 목록이 회원의 보일 만한 시도가 있는 주문 번호를 주문 번호마다 한 번씩, 큰 것부터 나눠 읽는다. 세 컬럼이 모두 인덱스에 있어 테이블 행을 읽지 않고 이어 볼 위치부터 필요한 만큼만 거꾸로 훑는다
- `idx_payment_status_reconcile (status, reconcile_count, last_reconcile_at)` — 대사·통지 대상 조회. 대사는 선두 `status` 로 크게 좁히고, 회차별로 나뉘는 `reconcile_count` 가 둘째, 임계 시각이 셋째로 범위를 좁힌다. 통지는 선두 `status` 로만 좁히고, `last_notify_at`·`id` 순 정렬은 인덱스를 타지 못해 걸러진 행을 따로 정렬한다

비고:
- **NULL 트릭 캡슐화**: `active_order_key` 값 set/해제는 상태 전이와 *같은 UPDATE* 안에서 도메인 메서드를 통해서만 일어난다. 따로 두면 상태와 슬롯이 어긋난다. 직접 UPDATE 금지
- **어느 경로로 종결되든 슬롯을 반납한다.** `FAILED`·`REJECTED`·`EXPIRED` 가 되면 NULL 로 비운다. 안 그러면 그 주문을 영영 다시 결제할 수 없다. 다만 새 요청이 남의 결제를 강제 종결시켜 슬롯을 가져가는 것은 `READY` 행에만 허용된다 (→ PR#305)
- **대사가 쓰는 시각은 셋 다 "마지막으로 무엇을 한 시각"** 이고, NULL 은 "아직 안 했다"는 뜻이다. 다음에 읽을 시각을 미리 계산해 넣지 않는다 — 간격 정책을 바꿔도 이미 쌓인 행에 반영되게 하려는 것이다. `created_at`·`updated_at` 으로는 대사 유예를 잴 수 없다 (→ PR#305)
- **`pg_payment_key` 에 유일 제약도 인덱스도 두지 않는다.** 그 값으로 결제 행을 찾는 조회를 만들지 않고, 클라이언트가 보내는 값을 검증 전에 채우므로 제약을 걸면 아무 번호나 실어 정당한 주인의 승인을 막을 수 있다 (→ PR#305)
- **FK**: `order_id`, `member_id` 는 FK 제약 없음 (참조용 값)
- unique key 대상 문자열 컬럼(`payment_number` 64, `idempotency_key` 64)은 `@Column(length=...)` 을 명시한다. utf8mb4 + InnoDB unique key 한도 3072 bytes 안에 들어오도록 산정

### `tbl_refund` (신설 — V12)

환불 사건. 결제와 각자 독립 aggregate 라 한 결제에 환불이 여러 건 딸릴 수 있다 (→ PR#305).

COLUMNS:
- `id (PK)`
- `payment_id BIGINT NOT NULL` — 소속 Payment PK 값. FK 제약 없음 (경계를 넘는 참조)
- `member_id BIGINT NULL` — 회원 취소 환불의 회원 번호. 취소 멱등 키를 같은 회원 안에서 하나로 묶는 범위다. 시스템 환불은 비운다 (V19)
- `refund_key VARCHAR(40) NOT NULL` — 환불 사건 키. `RF-` + 32자로 모두 길이가 같다. 시도 번호를 붙여 결제사 호출 멱등키를 만들고, 결제사 취소 내역에서는 취소 사유 맨 앞의 이 값으로 이 환불의 취소를 가른다. 길이가 같아 한 환불 키가 다른 환불 키의 앞부분이 되지 않는다. 파생값이 결제사 한도(64자)를 넘지 못하게 컬럼을 40자로 좁혔다
- `idempotency_key VARCHAR(64) NOT NULL` — 환불 요청 멱등키. 회원 환불은 밖에서 받은 취소 멱등 키를, 시스템이 만드는 환불은 `reason` 값을 담는다 (비우면 유일 검사에서 빠져 DB가 중복을 못 막는다). 비교 방식 `utf8mb4_0900_bin` (V21)
- `requester VARCHAR(20) NOT NULL` — enum. `MEMBER` / `SYSTEM`. 유일 제약에 들어가는 enum 이라 예외적으로 길이를 명시한다
- `amount BIGINT NOT NULL` — 이번 환불 금액
- `reason VARCHAR NOT NULL` — enum. `ORDER_CANCELED` / `AMOUNT_MISMATCH` / `METHOD_NOT_ALLOWED` / `ATTEMPT_NOT_PENDING` / `ORDER_NOT_INIT`
- `pg_idempotency_key VARCHAR(64) NOT NULL` — 결제사 호출 멱등키. `<refund_key>-<attempt_seq>` 다
- `status VARCHAR NOT NULL` — enum. `READY` / `IN_PROGRESS` / `UNKNOWN` / `SUCCEEDED` / `MANUAL_REVIEW`. 운영자 환불 대상인지는 이 값만 말한다
- `pg_transaction_id VARCHAR(64) NULL` — 이 환불의 결제사 취소의 거래 키. 결제사 취소로 완료할 때 채우며, 두 번 취소됐으면 먼저 성립한 것이다
- `pg_duplicate_cancel BOOLEAN NOT NULL DEFAULT FALSE` — 이 환불의 결제사 취소가 둘 이상이었나. 운영자가 구매자에게서 한 번 몫을 돌려받아야 한다 (V19)
- `pg_duplicate_detail VARCHAR(500) NULL` — 그때의 모든 거래 키 (V19)
- `review_code VARCHAR NULL` — enum. `CANCEL_DEADLINE_EXPIRED` / `CANCEL_NOT_ALLOWED` / `PG_REFUND_REJECTED` / `PG_CANCEL_AMOUNT_MISMATCH` / `UNSETTLED_TOO_LONG` / `REFUNDABLE_AMOUNT_EXCEEDED` / `PG_LOOKUP_UNANSWERED` / `PG_CANCEL_NOT_DONE` / `FOREIGN_CANCEL_EXISTS` / `PG_CANCEL_UNDETERMINED` / `RESEND_TOO_SOON`. 운영자 환불 대상으로 갈 때와 운영자 환불이 완료되지 못할 때마다 그 까닭으로 덮어쓰고, 결제사 취소로 완료돼도 지우지 않는다. 운영자 환불 대상인 이유(`NOT_COMPLETED`·`PG_REJECTED`)는 이 값에서 정해져 컬럼이 없다
- `review_detail VARCHAR(255) NULL` — 결제사 취소 답으로 운영자 환불 대상이 됐을 때 그 결제사 코드. 기록용이며 분기에 쓰지 않는다
- `reject_reason VARCHAR(255) NULL` — 환불 거절 사유. 까닭이 결제사 거절일 때 토스 오류 응답의 `message` 다. 운영자 환불 대상 목록과 운영자 환불 응답에 그대로 나간다 (V20)
- `pending_answer VARCHAR(255) NULL` — enum. `NO_ANSWER` / `IN_FLIGHT` / `REJECTED` / `CLAIMED_CANCELED` / `ANSWER_MISMATCH`. 마지막으로 보낸 결제사 취소의 답의 뜻이다. `UNKNOWN` 인 동안과 운영자 환불 대상으로 넘어간 뒤에 있고, 완료되면 지운다. 다음 차례에 같은 키로 보낼지, 새 키로 보낼지, 운영자 환불 대상으로 넘길지를 이 값으로 가른다. 보내지 않은 전이는 바꾸지 않는다 (V19)
- `last_requested_at DATETIME(6) NULL` — 결제사 취소를 마지막으로 보낸 시각. 보낸 적이 없으면 NULL 이다
- `last_reconcile_at DATETIME(6) NULL` — 마지막으로 환불 대사가 집은 시각
- `last_notify_at DATETIME(6) NULL` — 마지막으로 운영자에게 운영자 환불 대상 알림을 보낸 시각
- `completion_notify_at DATETIME(6) NULL` — 완료 알림을 보낸 시각. 보내는 데 성공한 뒤 채운다. 완료 알림은 결제사 취소가 둘 이상인 환불에만 보낸다 (V19)
- `retry_started_at DATETIME(6) NULL` — 운영자 환불이 이 환불을 집거나 보내기 직전 확인을 커밋한 시각. 1분이 지나면 멈춘 것으로 보고 다른 운영자 환불이 다시 집는다. 끝나면 지운다 (V20)
- `attempt_seq INT NOT NULL DEFAULT 0` — 시도 번호. 이 환불로 결제사에 새 멱등키를 낸 횟수이며, 같은 키로 다시 보내면 오르지 않는다
- `reconcile_count INT NOT NULL DEFAULT 0` — 환불 대사가 이 건을 집은 횟수. 다시 집는 간격을 고르는 데 쓴다
- `created_at DATETIME(6) NOT NULL`
- `updated_at DATETIME(6) NOT NULL`
- `version BIGINT NOT NULL` — `@Version` 낙관적 락

INDEX:
- `uk_refund_refund_key (refund_key) UNIQUE` — 환불 사건 키 유일 보장
- `uk_refund_payment_idempotency (payment_id, requester, idempotency_key) UNIQUE` — 한 결제에 같은 요청자·요청 키의 환불이 둘 생기는 것을 차단. 회원 번호가 없는 시스템 환불의 중복은 이 제약만 막는다
- `uk_refund_member_idempotency (member_id, idempotency_key) UNIQUE` — 같은 회원 안에서 취소 멱등 키 하나가 두 환불에 묶이는 것을 차단. `member_id` 가 NULL 인 시스템 환불은 MySQL이 겹친다고 보지 않아 이 제약에서 빠진다 (V19)
- `uk_refund_pg_idempotency_key (pg_idempotency_key) UNIQUE` — 두 환불이 같은 결제사 호출 멱등키를 갖는 것을 차단. 겹치는 것은 시도 번호를 안 올린 코드 버그일 때뿐이라, 그 버그를 드러내려고 둔다
- `idx_refund_payment (payment_id)` — 결제별 환불 조회
- `idx_refund_status_reconcile (status, reconcile_count, last_reconcile_at)` — 발송 배치·환불 대사·1시간 넘기기·환불 통지의 대상 조회. 모두 `status` 로 시작하는 조건을 쓴다
- `idx_refund_status_created (status, created_at, id)` — 운영자 환불 대상 목록을 열린 순서로 나눠 읽는다 (V20)

비고:
- **환불도 자기 낙관 락을 갖는다.** 환불을 *만드는* 것은 결제 행의 버전이 막고(그때만 한도가 바뀐다), 환불 하나를 *고치는* 것은 이 버전이 막는다
- **FK**: `payment_id`, `member_id` 는 FK 제약 없음. 환불이 독립 aggregate 가 되면서 이 참조가 경계를 넘게 됐고, 이 저장소는 경계를 넘는 외래 키를 두지 않는다
- 유일 제약이 넷인 것은 값의 책임이 달라서다 — 사건을 가리키고, 같은 요청이 두 번 오는 것을 결제 안에서(시스템 환불)와 회원 안에서(회원 취소) 막고, 한 번의 호출이 중복 전송되는 것을 결제사가 막게 한다. 두 요청 키 제약의 위반은 adapter가 같은 도메인 예외로 바꾼다
- **`EXPIRED` 가 없다** — 환불은 포기할 수 없어 "안 부른 채 끝남"이라는 종착이 없다
- 결제사를 거치지 않는 환불(카드 해지·취소 기한 만료 등)과 운영자 환불을 요청한 관리자 식별자는 범위 밖이라 컬럼을 두지 않았다

### `tbl_pg_call_log` (신설 — V12)

결제사를 부른 사실을 쌓는다. 승인 호출과 환불 취소 호출을 담고, 결제 키 조회는 담지 않는다. 판정에 쓰지 않고 문의·조사 때 근거로 본다 (→ PR#305).

COLUMNS:
- `id (PK)`
- `payment_id BIGINT NOT NULL` — 환불 호출도 결제에 딸리므로 항상 채운다
- `refund_id BIGINT NULL` — 환불 호출일 때만 채운다
- `call_type VARCHAR NOT NULL` — enum. `APPROVE` / `REFUND`
- `pg_idempotency_key VARCHAR(64) NOT NULL` — 그때 결제사에 실제로 보낸 멱등키. 승인은 결제 번호 그대로, 환불 취소는 그 환불의 `pg_idempotency_key` 다
- `requested_at DATETIME(6) NOT NULL` — 부른 시각. 행을 만들 때 채우고 이후 바뀌지 않는다
- `responded_at DATETIME(6) NULL` — 응답을 받은 시각
- `error_type VARCHAR NULL` — enum. `CONNECT` / `TIMEOUT` / `HTTP` / `PARSE` / `NONE`. 응답 원본으로 역산할 수 없어 따로 담는다
- `result_code VARCHAR(64) NULL` — 결제사가 준 결과 코드. 검색·집계용
- `http_status INT NULL`
- `raw_response TEXT NULL` — 응답에서 허용한 필드만 담는다. 본문을 읽지 못하면 HTTP 상태와 본문 길이만, 응답이 없으면 `CONNECT_FAILURE`·`READ_TIMEOUT` 중 하나만 담는다. 결제 키·카드 정보 같은 값을 남기지 않으려는 것이다
- `created_at DATETIME(6) NOT NULL`
- `updated_at DATETIME(6) NOT NULL`

INDEX:
- `idx_pg_call_log_payment_requested (payment_id, requested_at)` — 한 결제의 경위를 시간순으로
- `idx_pg_call_log_refund (refund_id)` — 환불 하나의 시도 이력
- `idx_pg_call_log_type_requested (call_type, requested_at)` — 시간대별 결제사 상태 조사

비고:
- **호출 직전에 행을 만들고(`requested_at` 만 채움), 결과를 받으면 그 행을 한 번 채운다.** 응답을 받은 뒤에 만들면 타임아웃일 때 행이 아예 안 생겨 요청이 갔는지를 영영 알 수 없다 — 그때가 바로 조사가 필요한 경우다. 재시도는 새 행이다
- **`version` 을 두지 않는다.** 한 행이 한 호출이고 결과를 채우는 UPDATE 가 한 번뿐이라 두 주체가 같은 행을 고칠 일이 없다
- **결제 트랜잭션과 섞이지 않는다.** 별도 트랜잭션으로 커밋해야 결제 쪽이 롤백돼도 "불렀다"는 사실이 남는다
- `responded_at` 이 비어 있어도 그것만으로 결과 불명인 건을 세지 않는다. 결과 반영이 이 행의 갱신보다 앞서므로 이미 확정된 건에도 빈 행이 남을 수 있다 — 결과 불명인지는 결제·환불 행의 상태가 말한다
- **FK**: `payment_id`, `refund_id` 는 FK 제약 없음 (참조용 값)

### `tbl_outbox_event`

COLUMNS:
- `id (PK)`
- `event_id (UNIQUE)`
- `event_type`
- `payload`
- `status`
- `attempt_count`
- `next_retry_at`
- `published_at`
- `last_error`
- `aggregate_type`
- `aggregate_id`
- `trace_id (VARCHAR(64) NULL)`

INDEX:
- `event_id (UNIQUE)`
- `idx_outbox_event_type_status_next_retry_id (event_type, status, next_retry_at, id)`

비고:
- `trace_id`는 outbox 생성 시점의 MDC traceId. relay 시 MDC로 복원되어 `TraceIdKafkaProducerInterceptor`가 Kafka 헤더 `X-Trace-Id`로 자동 전파한다. 형식은 `LogContext.isValidTraceId()`의 `^[A-Za-z0-9_-]{1,64}$`와 일치하며, 유효한 traceId가 없으면 `NULL`로 저장한다.

### `tbl_processed_event`

COLUMNS:
- `id (PK)`
- `event_id`
- `consumer_type`

INDEX:
- `idx_processed_event_event_id_consumer_type (event_id, consumer_type) UNIQUE`

## 주요 관계

- `tbl_member` 1:N `tbl_order`
- `tbl_order` 1:N `tbl_order_item`
- `tbl_order_item` 1:N `tbl_order_item_cancellation`
- `tbl_refund` 1:N `tbl_order_item_cancellation` (refundId 값 참조, FK 제약 없음)
- `tbl_product` 1:1 `tbl_stock`
- `tbl_product` 1:N `tbl_stock_history` (productId 값 참조, FK 제약 없음)
- `tbl_order` 1:N `tbl_stock_history` (orderId 값 참조, FK 제약 없음)
- `tbl_product` 1:N `tbl_order_item`
- `tbl_order` 1:N `tbl_payment` (orderId 값 참조, FK 제약 없음). 살아 있는 결제는 활성 슬롯 UNIQUE 로 최대 하나
- `tbl_payment` 1:N `tbl_refund` (paymentId 값 참조, FK 제약 없음)
- `tbl_payment` 1:N `tbl_pg_call_log`, `tbl_refund` 1:N `tbl_pg_call_log` (값 참조, FK 제약 없음)

> **V12 이전 관계**: `tbl_order` 1:N `tbl_payment_reservation`, `tbl_payment_reservation` 1:N `tbl_payment` 는 결제·환불 모델 재구성(→ PR#305)으로 폐기됐다. 예약 테이블이 사라지고 그 역할을 결제 행이 흡수했다.
