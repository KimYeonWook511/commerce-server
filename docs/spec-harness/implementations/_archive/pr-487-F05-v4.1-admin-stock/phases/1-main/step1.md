# Step 1 — stock-row-on-product-create

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

상품을 등록하면 수량 0인 재고 행이 함께 생기게 하고, 초기 재고 만들기 API를 없앤다.

## 관련 문서

- `docs/spec-harness/implementations/F05-v4.1-admin-stock/verification.md` — 머리의 확인 방법과, 아래 `## 검증 대상`에 적은 번호의 줄
- `docs/spec-harness/implementations/F05-v4.1-admin-stock/architecture.md` — '바뀌는 것'의 `CreateProductService`, '오류 코드'의 지우는 상수
- `docs/spec-harness/implementations/F05-v4.1-admin-stock/data-model.md` — '용어', '불변식' 1번
- `docs/spec-harness/implementations/F05-v4.1-admin-stock/adr.md` — ADR-L1(재고 행을 상품 등록 때 만든다)
- `docs/conventions/package-structure.md`, `docs/conventions/exception.md`, `docs/conventions/persistence.md`, `docs/conventions/testing.md`, `docs/conventions/logging.md`
- `src/main/java/com/commerce/product/application/service/ProductService.java`, `src/main/java/com/commerce/product/presentation/http/AdminProductController.java` — 옮길 상품 등록과 부르는 곳
- `src/main/java/com/commerce/stock/application/service/AdminInitializeStockService.java`, `src/main/java/com/commerce/stock/presentation/http/AdminStockController.java` — 없앨 초기 재고 만들기
- `docs/spec-harness/implementations/F05-v4.1-admin-stock/common-handling-checks.md` — 공통 처리로 둔 예외를 적는 곳

## 검증 대상

- P-SCN-016 초기 재고 API는 성공 응답을 받지 않고 재고와 이력이 그대로다 (F05-FR-006)
- P-SCN-020 상품을 등록하면 수량 0인 재고 행이 하나 생기고, 재고 행 저장이 실패하면 상품도 남지 않는다 (F05-FR-001, F05-FR-002)
- `Stock.create`는 음수를 거부하고 0은 받는다. 단위로 확인한다 (`data-model.md` 불변식 1)

## 구현 지시

1. 위 검증 대상을 테스트로 옮기는 것부터 한다. `verification.md`의 각 줄이 정한 방법(슬라이스·단위·통합·동시성·마이그레이션)과 값·경계를 그대로 쓴다.
2. `product/application/service/CreateProductService`를 만들고 `ProductService.createProduct`를 옮긴다. 상품을 저장한 뒤 같은 트랜잭션에서 `Stock.create(상품 번호, 0)`을 저장한다. 응답과 INFO 로그는 전과 같다. `AdminProductController`의 등록이 이 서비스를 부른다.
3. `Stock.create`가 음수를 `IllegalArgumentException`으로 거부한다.
4. `AdminStockController`의 초기 재고 만들기와 `AdminInitializeStockService`, 그것만 쓰던 요청·command·result, `StockErrorCode`의 `STOCK_ALREADY_EXISTS`·`INVALID_STOCK_QUANTITY`를 지운다. 그 테스트도 지운다.
5. 상품 등록 서비스나 API로 상품을 만든 뒤 재고 행을 따로 넣던 테스트는 상품마다 재고 행이 하나라는 유일 제약(`uk_stock_product_id`)에 걸린다. 이미 생긴 재고 행의 수량을 바꾸는 방식으로 고친다. 상품을 repository로 직접 저장하는 테스트는 그대로 둔다.
6. spec에 없는 예외를 만나거나 멈출 때(`status: blocked`)는 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 공통 처리로 두었으면 `docs/spec-harness/implementations/F05-v4.1-admin-stock/common-handling-checks.md`에 `- [ ]` 한 항목으로 어떤 상황인지와, 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 코드·테스트 이름·주석에 `F05-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: 코드 주석·테스트명에 spec 내부 ID를 남기지 않는다(`CLAUDE.md` '핵심 규칙'). 근거가 필요하면 문장으로 적는다.
- 하지 마라: `upstream/`과 루트 문서(`docs/api-spec.md`·`docs/db-schema.md`·`docs/architecture.md`·`docs/adr/`·`docs/conventions/`)를 고치는 것. 이유: 가져온 기능 spec은 읽기만 하고, 루트 문서는 모든 step이 끝난 뒤 한 번에 고친다.
- 하지 마라: 마이그레이션 스크립트를 만드는 것. 이유: 기존 상품의 재고 행 채우기는 다음 step의 `V27__record_every_stock_change.sql` 하나에 이력 테이블 변경과 함께 넣는다.
- 하지 마라: 운영자의 늘리기·줄이기·이력 조회와 주문의 재고 서비스를 고치는 것. 이유: 다음 step들이 한다.
- 하지 마라: 기존 테스트가 기대하는 응답·재고 수량·주문 상태를 바꾸는 것. 이유: 이 step은 테스트가 재고를 준비하는 방법만 바꾼다.

## Acceptance Criteria

```bash
test -f src/main/java/com/commerce/product/application/service/CreateProductService.java
# expect: 1
test -f src/main/java/com/commerce/stock/application/service/AdminInitializeStockService.java
# expect: 1
grep -rqE "STOCK_ALREADY_EXISTS|INVALID_STOCK_QUANTITY" src
./gradlew test
./gradlew integrationTest
./gradlew concurrencyTest
./gradlew batchTest
```
