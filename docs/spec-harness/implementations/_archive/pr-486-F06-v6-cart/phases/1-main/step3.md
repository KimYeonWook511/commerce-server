# Step 3 — cart-overlap-lock-order-and-count

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

여러 상품의 삭제와 결제 완료가 같은 순서로 행을 잠그게 해 결제 완료가 데드락으로 지지 않게 하고, 요청이 겹칠 때의 상품 수와 결제 완료 결과가 계약대로인지 확인한다.

## 관련 문서

- `docs/spec-harness/implementations/F06-v6-cart/verification.md` — 머리의 확인 방법과, 아래 `## 검증 대상`에 적은 번호의 줄
- `docs/spec-harness/implementations/F06-v6-cart/architecture.md` — '쓰는 SQL', '응답의 장바구니 상품 수', '결제 완료와 겹칠 때'
- `docs/spec-harness/implementations/F06-v6-cart/adr.md` — ADR-L1(인덱스 힌트와 실험 결과), ADR-L2(결제 완료의 빼기)
- `docs/spec-harness/implementations/F06-v6-cart/spec.md` — '플랫폼 요구'
- `docs/conventions/testing.md`, `docs/conventions/persistence.md`
- `src/main/java/com/commerce/cart/infrastructure/persistence/JpaCartItemRepository.java`, `src/main/java/com/commerce/cart/infrastructure/persistence/CartItemSubtractorAdapter.java` — 앞 step이 만든 SQL과 결제 완료의 빼기
- `src/test/java/com/commerce/payment/application/usecase/concurrency/PaymentCompleteCartRemovalConcurrencyTest.java`, `src/test/java/com/commerce/product/application/service/concurrency/ProductServiceConcurrencyTest.java` — 순서를 만들고 잠금을 기다리는지 확인하는 기존 도구
- `docs/spec-harness/implementations/F06-v6-cart/common-handling-checks.md` — 공통 처리로 둔 예외를 적는 곳

## 검증 대상

- F06-SCN-030 겹친 요청의 결과는 상품 수에 반영될 수 있고 먼저 처리된 것의 결과는 빠지지 않는다. 네 경우 모두 (F06-FR-001, F06-FR-007, F06-FR-013)
- P-SCN-007 섞어 보낸 요청의 결과가 어떤 한 순서로 처리한 결과와 같다 (F06-FR-001, F06-FR-006, F06-FR-007, P-FR-002)
- P-SCN-009 상품 20개에서 결제 완료와 새 상품 담기가 겹친다 (P-FR-001, F06-FR-003)
- P-SCN-014 읽은 뒤 빠진 상품은 새 상품으로 다시 담긴다 (P-FR-001, F06-FR-001)
- P-SCN-020 주문한 상품 일부의 삭제와 결제 완료가 겹친다 (P-FR-001)
- P-SCN-022 수량 변경과 두 상품 삭제의 상품 수 (F06-FR-006, F06-FR-007, F06-SCN-030)
- P-SCN-023 여러 상품의 삭제와 결제 완료가 상품 번호 순으로 잠근다 (P-FR-001, F06-FR-007)

## 구현 지시

1. 위 검증 대상을 테스트로 옮기는 것부터 한다. `verification.md`의 각 줄이 정한 방법(슬라이스·단위·통합·동시성·마이그레이션)과 값·경계를 그대로 쓴다.
2. `deleteAll`과 `findAllByMemberIdAndProductIdInForUpdate`에 `/*+ INDEX(tbl_cart_item uk_cart_item_member_product) */` 힌트를 함께 붙인다. SQL은 `architecture.md` '쓰는 SQL'의 문장을 그대로 쓴다. 결제 완료의 조회는 native query가 되므로 `@Lock(PESSIMISTIC_WRITE)`을 빼고 문장 안의 `FOR UPDATE`로 잠근다.
3. 두 SQL 옆 주석에 힌트를 함께 두는 이유를 한 문장으로 적는다. 힌트가 없으면 작은 테이블에서 잠그는 순서가 달라져 결제 완료가 데드락으로 롤백될 수 있다는 내용이다.
4. 담기·수량 변경·삭제를 섞는 테스트에서 허용하는 서버 오류는 담기의 `CART_CONTENTION_EXHAUSTED`뿐이다. 응답 코드 `INTERNAL_ERROR`만 보고 판별하지 않는다. 락 대기 시간 초과도 같은 응답이기 때문이다. 장바구니에 없는 번호가 섞인 삭제와 겹치는 새 상품 담기는 둘까지만 둔다. 셋 이상이면 삭제도 드물게 세 번 다 질 수 있다.
5. 결제 완료의 조회를 H2에서 부르던 테스트가 남아 있으면 Testcontainers MySQL로 옮긴다.
6. spec에 없는 예외를 만나거나 멈출 때(`status: blocked`)는 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 공통 처리로 두었으면 `docs/spec-harness/implementations/F06-v6-cart/common-handling-checks.md`에 `- [ ]` 한 항목으로 어떤 상황인지와, 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 코드·테스트 이름·주석에 `F06-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: 코드 주석·테스트명에 spec 내부 ID를 남기지 않는다(`CLAUDE.md` '핵심 규칙'). 근거가 필요하면 문장으로 적는다. 고치거나 옮기는 장바구니 코드와 테스트에 남은 옛 표기(`결정 8`, `결정 6-5` 등)도 지운다.
- 하지 마라: `upstream/`과 루트 문서(`docs/api-spec.md`·`docs/db-schema.md`·`docs/architecture.md`·`docs/adr/`·`docs/conventions/`)를 고치는 것. 이유: 가져온 기능 spec은 읽기만 하고, 루트 문서는 모든 step이 끝난 뒤 한 번에 고친다.
- 하지 마라: 힌트를 한쪽에만 두는 것. 이유: ADR-L1의 실험에서 삭제에만 붙였을 때 결제 완료의 절반가량이 데드락으로 롤백됐다.
- 하지 마라: `ORDER BY`만으로 잠그는 순서가 정해진다고 보는 것. 이유: `ORDER BY`는 결과의 순서만 정한다.
- 하지 마라: P-SCN-023 테스트의 `tbl_cart_item`에 다른 회원의 행이나 더 많은 행을 넣는 것. 이유: 행이 많으면 힌트가 없어도 인덱스를 써서, 힌트가 빠져도 통과한다.
- 하지 마라: 상품 수 테스트에서 `countItems`의 결과를 mock으로 정하는 것. 이유: 세는 때를 확인하는 테스트라 실제로 세야 한다. 멈추는 용도의 spy는 쓸 수 있다.
- 하지 마라: 동시성 테스트의 순서를 `Thread.sleep`으로 맞추는 것. 이유: 느린 환경에서 의도한 순서가 만들어지지 않아도 통과한다.

## Acceptance Criteria

```bash
grep -q 'INDEX(tbl_cart_item uk_cart_item_member_product)' src/main/java/com/commerce/cart/infrastructure/persistence/JpaCartItemRepository.java
./gradlew test
./gradlew integrationTest
./gradlew concurrencyTest
./gradlew batchTest
```
