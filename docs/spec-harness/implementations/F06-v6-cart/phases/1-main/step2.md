# Step 2 — cart-write

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

담기·수량 변경·삭제를 계약에 맞추고, 겹친 요청의 충돌은 조건부 SQL로 막는다. `tbl_cart_item`의 `version` 컬럼과 낙관 락을 없앤다.

## 관련 문서

- `docs/spec-harness/implementations/F06-v6-cart/verification.md` — 머리의 확인 방법과, 아래 `## 검증 대상`에 적은 번호의 줄
- `docs/spec-harness/implementations/F06-v6-cart/architecture.md` — 전체. 특히 '요청 읽기', '담기 흐름', '수량 변경·삭제 흐름', '쓰는 SQL', '격리 수준', '응답의 장바구니 상품 수'
- `docs/spec-harness/implementations/F06-v6-cart/adr.md` — ADR-L1(조건부 SQL과 격리 수준), ADR-L3(데드락을 다시 시도하는 범위)
- `docs/spec-harness/implementations/F06-v6-cart/data-model.md` — '불변식', '상태 전이'
- `docs/spec-harness/implementations/F06-v6-cart/db-schema.md` — `version` 컬럼 삭제와 V26
- `docs/spec-harness/implementations/F06-v6-cart/spec.md` — '플랫폼 요구', '## Clarifications'
- `docs/spec-harness/implementations/F06-v6-cart/upstream/contract.md`, `docs/spec-harness/implementations/F06-v6-cart/upstream/openapi.yaml` — 세 요청의 필드, 판정 순서, 오류 코드
- `docs/spec-harness/implementations/F06-v6-cart/plan.md` — '원칙 점검'(고칠 규칙 문서), '복잡도·예외 기록'
- `docs/conventions/package-structure.md`, `docs/conventions/persistence.md`, `docs/conventions/testing.md`, `docs/conventions/logging.md`
- `docs/conventions/exception.md`, `docs/conventions/optimistic-lock.md` — 장바구니 쓰기의 데드락과 유일 제약 위반을 다시 처리하는 것은 이 두 문서의 규칙과 다르다. 승인된 예외이므로 `adr.md`의 ADR-L1·ADR-L3을 따른다. 두 문서는 모든 step이 끝난 뒤 고친다
- `src/main/java/com/commerce/product/presentation/http/request/ProductWriteRequest.java` — `JsonNode`에서 값을 읽고 필드별 사유를 모으는 기존 방식
- `src/main/java/com/commerce/order/application/usecase/CreateOrderUseCase.java`, `src/main/java/com/commerce/common/retry/ContentionRetry.java` — 겹쳐서 진 요청을 처음부터 다시 하는 기존 방식
- `src/main/java/com/commerce/order/infrastructure/persistence/OrderRepositoryAdapter.java` — 유일 제약 이름으로 위반을 가려 도메인 예외로 바꾸는 기존 방식
- `src/test/java/com/commerce/product/application/service/concurrency/ProductServiceConcurrencyTest.java` — 다른 트랜잭션이 잠금을 기다리는지 확인하는 기존 방식
- `src/test/java/com/commerce/payment/infrastructure/persistence/RefundMemberKeyMigrationIntegrationTest.java` — 마이그레이션 테스트의 모양
- `docs/spec-harness/implementations/F06-v6-cart/common-handling-checks.md` — 공통 처리로 둔 예외를 적는 곳

## 검증 대상

- F06-SCN-001 빈 장바구니에 담는다 (F06-FR-001, F06-SC-001)
- F06-SCN-002 이미 있는 상품을 담으면 수량이 더해진다 (F06-FR-001, F06-SC-001)
- F06-SCN-003 담기의 수량 범위 (F06-FR-001, F06-SC-005)
- F06-SCN-004 품절로 보이거나 판매 종료인 상품은 담기지 않는다 (F06-FR-002, F06-SC-005)
- F06-SCN-005 재고보다 많이 담아도 담긴다: 담기 쪽 (F06-FR-002, F06-FR-004, F06-FR-005, F06-SC-002)
- F06-SCN-006 상품 20개 상한과 이미 20개를 넘은 장바구니 (F06-FR-003, F06-SC-005)
- F06-SCN-007 다시 담아도 담은 순서가 바뀌지 않는다: 담기 쪽 (F06-FR-004, F06-SC-001)
- F06-SCN-010 판매 종료인 장바구니 상품은 더 담기지 않는다 (F06-FR-002, F06-FR-005)
- F06-SCN-011 수량을 바꾼다 (F06-FR-006, F06-SC-001)
- F06-SCN-012 장바구니에 없는 상품의 수량 변경은 `CART_ITEM_NOT_FOUND` (F06-FR-006)
- F06-SCN-013 여러 상품을 한 번에 지운다 (F06-FR-007, F06-SC-001)
- F06-SCN-017 로그인하지 않은 쓰기는 `UNAUTHORIZED`이고 다른 회원의 장바구니를 바꾸지 못한다: 쓰기 쪽 (F06-FR-010)
- F06-SCN-020 한도를 넘는 두 담기를 동시에 보내면 하나만 담긴다 (F06-FR-001, F06-FR-003)
- F06-SCN-022 판정 순서 (F06-FR-001, F06-FR-002, F06-FR-003, F06-FR-006)
- F06-SCN-024 지운 상품은 다음 조회에 없다 (F06-FR-011)
- P-SCN-001 담기와 수량 변경의 형식 오류는 `INVALID_REQUEST` (F06-FR-001, F06-FR-006)
- P-SCN-002 `int`나 64비트를 넘는 수량은 범위 밖이다 (F06-SCN-003, F06-SCN-011)
- P-SCN-003 `productIds`의 형식 오류는 하나도 지우지 않는다 (F06-FR-007)
- P-SCN-004 64비트를 넘는 상품 번호 (F06-FR-002, F06-FR-006, F06-FR-007)
- P-SCN-005 판정 순서가 겹치면 앞의 것으로 답한다 (F06-FR-001, F06-FR-006, F06-FR-010)
- P-SCN-006 같은 새 상품의 담기나 첫 담기가 겹친다 (F06-FR-001, P-FR-002)
- P-SCN-008 결제 완료와 같은 상품의 담기·수량 변경·삭제가 겹친다 (P-FR-001)
- P-SCN-010 여러 상품을 지우다 DB 오류가 나면 하나도 지워지지 않는다 (F06-FR-007)
- P-SCN-012 19개에서 겹친 새 상품은 앞 담기의 커밋을 기다린다 (F06-FR-003, F06-SCN-020)
- P-SCN-013 데드락은 다시 처리하고 락 대기 시간 초과는 다시 하지 않는다 (P-FR-002)
- P-SCN-015 V26을 적용해도 기존 장바구니가 그대로다 (F06-FR-003)
- P-SCN-018 지운 상품을 다시 담으면 맨 앞에 온다 (F06-FR-004)
- P-SCN-019 19개에서 같은 새 상품을 겹쳐 담으면 수량이 더해진다 (F06-FR-001, F06-FR-003, P-FR-002)
- P-SCN-021 `CartService`가 범위 밖 수량을 거부한다 (F06-SCN-003, F06-SCN-011)

## 구현 지시

1. 위 검증 대상을 테스트로 옮기는 것부터 한다. `verification.md`의 각 줄이 정한 방법(슬라이스·단위·통합·동시성·마이그레이션)과 값·경계를 그대로 쓴다.
2. domain에 `CartRules`(수량 1~99, 상품 수 상한 20, `BigInteger` 수량이 범위 안인지)를 만들고, `CartItem`에서 `@Version`을 빼고 `quantityAfterAdding`을 둔다. `CartItem`의 `changeQuantity`·`increaseQuantity`는 두 메서드의 테스트와 함께 지우고, 수량 범위 상수는 `CartRules`에만 둔다. `CartErrorCode`의 코드 이름을 계약의 이름으로 바꾸고 `CART_CONTENTION_EXHAUSTED`(응답은 `INTERNAL_ERROR`)와 `CartChangedConcurrentlyException`을 더한다.
3. `src/main/resources/db/migration/V26__drop_cart_item_version.sql`로 `version` 컬럼을 지운다.
4. `CartItemRepository`와 adapter에 `addQuantity`·`insertIfNotFull`·`changeQuantity`·`deleteAll`과 상품 수를 세는 메서드를 둔다. SQL은 `architecture.md` '쓰는 SQL'의 문장을 그대로 쓰되, `deleteAll`의 인덱스 힌트는 다음 step에서 결제 완료의 조회와 함께 붙인다. adapter가 `uk_cart_item_member_product` 위반과 MySQL 오류 1213을 `CartChangedConcurrentlyException`으로 바꾼다. `save`의 주석에는 이미 있는 행의 수량을 저장할 때만 쓰고 새 상품은 `insertIfNotFull`로 넣는다고 적는다.
5. `CartService`에 `add`·`changeQuantity`·`remove`·`countItems`를 더한다. 흐름은 `architecture.md` '담기 흐름'과 '수량 변경·삭제 흐름'을 따른다. `add`에는 `Isolation.REPEATABLE_READ`를 적는다. 세 쓰기에 INFO 로그를 둔다(`architecture.md` '예외 및 실패 처리'). usecase와 `CartService`는 command나 값만 받고 presentation의 요청 클래스를 import하지 않는다. `AddCartItemService`·`UpdateCartItemQuantityService`·`RemoveCartItemService`는 없앤다.
6. `AddCartItemUseCase`·`UpdateCartItemQuantityUseCase`·`RemoveCartItemsUseCase`가 `ContentionRetry`로 쓰기를 부르고, 끝난 뒤 `countItems`를 따로 부른다. `CartChangedConcurrentlyException`일 때만 다시 하고, 세 번 모두 지면 `CART_CONTENTION_EXHAUSTED`를 던진다. `ContentionRetry`의 클래스 주석에 장바구니 쓰기는 데드락으로 져도 다시 한다는 예외를 적는다.
7. `CartController`와 요청 클래스 셋을 `architecture.md` '요청 읽기'의 순서대로 만든다. 쉼표로 이은 상품 번호 목록(`productIds`)은 문자열 하나로 받아 직접 나누고, `1,2,`처럼 끝에 있는 빈 값도 버리지 않고 `INVALID_REQUEST`로 거부한다. `DELETE /cart/items/{productId}`를 없애고 `DELETE /cart/items?productIds=`를 둔다. 담기의 응답 상태는 201이다.
8. 결제 완료의 빼기(`CartItemSubtractorAdapter`)는 흐름을 그대로 두고 낙관 락을 설명하는 주석만 고친다. `PaymentCompleteCartRemovalConcurrencyTest`에서 낙관 락에 져 다시 읽는 것을 확인하던 부분은 P-SCN-008의 두 순서를 확인하는 테스트로 바꾼다. 같은 결제 시도의 확정이 겹치는 테스트와 두 결제 완료가 겹치는 테스트는 그대로 통과해야 한다.
9. 다른 회원의 장바구니에 상품 20개가 담겨 있어도 담기·수량 변경·삭제 응답의 상품 수가 요청한 회원의 것만 센 값인지 통합 테스트로 확인한다.
10. 담기(있는 상품·새 상품)·수량 변경·삭제의 데드락 테스트는 데드락에서 장바구니 요청이 지게 만들고, 응답과 함께 쓰기가 다시 불린 것까지 확인한다. 상대 트랜잭션이 먼저 다른 테이블의 행을 여러 개 고쳐 두면 고친 행이 적은 장바구니 요청이 롤백된다. 있는 상품의 담기·수량 변경·삭제는 상대가 그 행을 기본 키로 잠근다. 장바구니 요청이 기다리기 시작하면 상대가 같은 행을 유일 인덱스로 잠가 데드락을 만든다. 새 상품의 담기는 상대가 그 회원의 두 상품 가운데 번호가 큰 행을 유일 인덱스로 먼저 잠근다. 담기가 기다리기 시작하면 상대가 번호가 작은 행을 잠근다.
11. 신규 회원 10명이 동시에 처음 담는 테스트는 20번 되풀이한다. 되풀이마다 다음을 확인한다. 적어도 5명은 성공한다. 성공한 회원의 장바구니에는 그 상품이 담은 수량으로 있다. 실패는 `CART_CONTENTION_EXHAUSTED`뿐이고, 실패한 회원의 장바구니는 비어 있다. 재시도 횟수는 세 번 그대로 둔다.
12. `CartConcurrencyTest`를 Testcontainers MySQL로 옮긴다. 이미 있는 상품의 겹친 담기는 한도 안이면 모두 성공하고 수량의 합이 맞는지 확인하며, 낙관 락에 진 요청을 허용하던 단언은 없앤다.
13. 옛 서비스·요청·오류 코드를 쓰는 테스트를 새 구조로 옮긴다. MySQL 문법을 쓰는 메서드는 H2 슬라이스가 아니라 Testcontainers MySQL로 확인한다.
14. spec에 없는 예외를 만나거나 멈출 때(`status: blocked`)는 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 공통 처리로 두었으면 `docs/spec-harness/implementations/F06-v6-cart/common-handling-checks.md`에 `- [ ]` 한 항목으로 어떤 상황인지와, 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 코드·테스트 이름·주석에 `F06-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: 코드 주석·테스트명에 spec 내부 ID를 남기지 않는다(`CLAUDE.md` '핵심 규칙'). 근거가 필요하면 문장으로 적는다. 고치거나 옮기는 장바구니 코드와 테스트에 남은 옛 표기(`결정 8`, `결정 6-5` 등)도 지운다.
- 하지 마라: `upstream/`과 루트 문서(`docs/api-spec.md`·`docs/db-schema.md`·`docs/architecture.md`·`docs/adr/`·`docs/conventions/`)를 고치는 것. 이유: 가져온 기능 spec은 읽기만 하고, 루트 문서는 모든 step이 끝난 뒤 한 번에 고친다.
- 하지 마라: `UPDATE`를 먼저 하고 바뀐 행이 없으면 `INSERT`하는 순서로 담기를 바꾸는 것. 이유: 없는 행의 `UPDATE`가 빈 구간을 잠가 겹친 담기의 데드락이 늘고, ADR-L1의 섞은 부하 실험에서는 이 순서에서만 세 번 다 지는 요청이 나왔다.
- 하지 마라: `insertIfNotFull`의 상품 수를 서브쿼리로 세는 것. 이유: MySQL 문서가 허용하지 않는다고 적은 형태다.
- 하지 마라: usecase에 `@Transactional`을 두거나 상품 수 세기를 쓰기 메서드 안으로 옮기는 것. 이유: 커밋한 뒤 새 트랜잭션에서 세야 먼저 처리된 요청의 결과가 상품 수에서 빠지지 않는다.
- 하지 마라: 락 대기 시간 초과(MySQL 오류 1205)를 `CartChangedConcurrentlyException`으로 바꾸는 것. 이유: 락 대기 한 번에 수십 초가 걸리므로, 다시 하면 요청 스레드와 DB 연결을 그만큼 더 오래 잡는다.
- 하지 마라: `int`나 `long`으로 줄인 뒤 수량과 상품 번호의 범위를 확인하는 것. 이유: 4294967298이 `int`에서 2로 잘려 담긴다.
- 하지 마라: 이미 적용된 V1~V25 스크립트를 고치는 것. 이유: Flyway checksum이 어긋나 이미 적용된 DB가 깨진다.
- 하지 마라: 동시성 테스트의 순서를 `Thread.sleep`으로 맞추는 것. 이유: 느린 환경에서 의도한 순서가 만들어지지 않아도 통과한다. `testing.md`의 결정론적 제어 패턴을 쓴다.

## Acceptance Criteria

```bash
test -f src/main/resources/db/migration/V26__drop_cart_item_version.sql
# expect: 1
test -f src/main/java/com/commerce/cart/application/service/AddCartItemService.java
# expect: 1
test -f src/main/java/com/commerce/cart/application/service/UpdateCartItemQuantityService.java
# expect: 1
test -f src/main/java/com/commerce/cart/application/service/RemoveCartItemService.java
# expect: 1
test -f src/main/java/com/commerce/cart/application/usecase/RemoveCartItemUseCase.java
./gradlew test
./gradlew integrationTest
./gradlew concurrencyTest
```
