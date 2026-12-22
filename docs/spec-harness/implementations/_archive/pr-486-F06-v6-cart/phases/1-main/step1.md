# Step 1 — cart-query

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

장바구니 조회(`GET /cart`)를 계약에 맞춘다. 응답에 살 수 있는지·재고 수량·장바구니 상품 수를 추가하고 합계를 없앤다. 담기·수량 변경·삭제는 다음 step에서 바꾼다.

## 관련 문서

- `docs/spec-harness/implementations/F06-v6-cart/verification.md` — 머리의 확인 방법과, 아래 `## 검증 대상`에 적은 번호의 줄
- `docs/spec-harness/implementations/F06-v6-cart/architecture.md` — '바뀌는 것', '조회 흐름', '격리 수준'
- `docs/spec-harness/implementations/F06-v6-cart/data-model.md` — '용어'
- `docs/spec-harness/implementations/F06-v6-cart/upstream/contract.md`, `docs/spec-harness/implementations/F06-v6-cart/upstream/openapi.yaml` — `GET /cart` 응답의 필드와 살 수 있는지의 네 값
- `docs/conventions/package-structure.md`, `docs/conventions/testing.md`, `docs/conventions/logging.md`
- `src/main/java/com/commerce/product/application/service/ProductService.java` — 같은 스냅샷에서 상품과 재고를 읽는 기존 조회
- `src/main/java/com/commerce/stock/domain/repository/StockRepository.java` — `findQuantitiesByProductIds`
- `src/main/java/com/commerce/cart/application/service/GetMyCartService.java` — 바꿀 조회
- `docs/spec-harness/implementations/F06-v6-cart/common-handling-checks.md` — 공통 처리로 둔 예외를 적는 곳

## 검증 대상

- F06-SCN-005 재고가 장바구니 수량보다 적으면 `INSUFFICIENT_STOCK`과 재고 수량이 온다: 조회 쪽 (F06-FR-002, F06-FR-004, F06-FR-005, F06-SC-002)
- F06-SCN-007 최근 담은 순서와 상품마다 일곱 값, 응답의 여덟 필드와 상품 수, 합계 없음: 조회 쪽 (F06-FR-004, F06-SC-001)
- F06-SCN-008 가격을 바꾸면 다음 조회의 가격과 줄 금액이 바뀐다 (F06-FR-004, F06-FR-011, F06-FR-013, F06-SC-001)
- F06-SCN-009 살 수 있는지 네 값과 판매 종료 상품의 `null` 값 (F06-FR-005, F06-FR-011, F06-FR-013, F06-SC-002)
- F06-SCN-017 로그인하지 않은 조회는 `UNAUTHORIZED`이고 다른 회원의 상품이 조회에 없다: 조회 쪽 (F06-FR-010)
- F06-SCN-023 담은 때가 같은 상품들의 순서가 조회마다 같다 (F06-FR-004)
- P-SCN-011 주문 생성, 상품 수정·삭제, 재고 변경 뒤에도 장바구니의 상품과 수량이 그대로다 (F06-FR-013)
- P-SCN-016 조회 도중 가격과 재고가 바뀌어도 응답의 값은 모두 바뀌기 전 것이다 (F06-FR-004, F06-FR-011)
- P-SCN-017 상품 행이 없는 장바구니 상품은 목록과 개수에서 빠진다 (F06-FR-004)

## 구현 지시

1. 위 검증 대상을 테스트로 옮기는 것부터 한다. `verification.md`의 각 줄이 정한 방법(슬라이스·단위·통합·동시성·마이그레이션)과 값·경계를 그대로 쓴다.
2. domain에 `CartItemAvailability`를 만든다. 네 값과 판정 `of(판매 종료인지, 품절로 보이는지, 재고 수량, 장바구니 수량)`을 둔다. 판매 종료는 `!Product.isPubliclyVisible()`, 품절로 보이는지는 `Product.isShownSoldOut(재고 수량)`으로 구한다.
3. `CartService`를 만들고 `getMyCart(memberId)`를 `@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)`로 둔다. `architecture.md` '조회 흐름'의 네 단계를 따른다. 재고 행이 없는 상품의 재고는 0이다. `GetMyCartService`는 없앤다.
4. 장바구니 상품의 정렬을 `createdAt desc, id desc`로 바꾼다.
5. `CartResult`·`CartItemResult`를 `upstream/openapi.yaml`의 필드로 맞춘다. `totalAmount`와 `unavailable`은 없애고, 값이 없는 필드는 빼지 말고 `null`로 싣는다.
6. `GET /cart`의 옛 필드를 보는 기존 테스트를 새 응답에 맞게 고친다.
7. spec에 없는 예외를 만나거나 멈출 때(`status: blocked`)는 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 공통 처리로 두었으면 `docs/spec-harness/implementations/F06-v6-cart/common-handling-checks.md`에 `- [ ]` 한 항목으로 어떤 상황인지와, 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 코드·테스트 이름·주석에 `F06-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: 코드 주석·테스트명에 spec 내부 ID를 남기지 않는다(`CLAUDE.md` '핵심 규칙'). 근거가 필요하면 문장으로 적는다. 고치거나 옮기는 장바구니 코드와 테스트에 남은 옛 표기(`결정 8`, `결정 6-5` 등)도 지운다.
- 하지 마라: `upstream/`과 루트 문서(`docs/api-spec.md`·`docs/db-schema.md`·`docs/architecture.md`·`docs/adr/`·`docs/conventions/`)를 고치는 것. 이유: 가져온 기능 spec은 읽기만 하고, 루트 문서는 모든 step이 끝난 뒤 한 번에 고친다.
- 하지 마라: 담기·수량 변경·삭제의 요청·응답·오류 코드와 `tbl_cart_item`의 컬럼을 바꾸는 것. 이유: 다음 step의 범위다.
- 하지 마라: 살 수 있는지를 저장하거나 캐시에 두는 것. 이유: 조회할 때마다 지금의 상품과 재고로 정해야 한다(`data-model.md` '용어').
- 하지 마라: 새 테스트의 준비 데이터를 담기 usecase로 만드는 것. 이유: 다음 step에서 담기의 요청 형태가 바뀐다. `CartPersistenceTestSupport`로 넣는다.

## Acceptance Criteria

```bash
# expect: 1
test -f src/main/java/com/commerce/cart/application/service/GetMyCartService.java
./gradlew test
./gradlew integrationTest
./gradlew concurrencyTest
```
