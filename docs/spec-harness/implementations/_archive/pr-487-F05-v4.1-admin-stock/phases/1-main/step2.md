# Step 2 — operator-stock-api

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

운영자의 재고 조회·늘리기·줄이기·이력 조회를 계약에 맞춘다. 이력 테이블을 새 모양으로 바꾸고, 같은 재고 멱등 키로 다시 오거나 겹쳐 온 요청은 한 번만 반영한다.

## 관련 문서

- `docs/spec-harness/implementations/F05-v4.1-admin-stock/verification.md` — 머리의 확인 방법과, 아래 `## 검증 대상`에 적은 번호의 줄
- `docs/spec-harness/implementations/F05-v4.1-admin-stock/architecture.md` — 전체. 특히 '요청 읽기', '늘리기·줄이기 흐름', '조회', '오류 코드'
- `docs/spec-harness/implementations/F05-v4.1-admin-stock/data-model.md` — '용어', '불변식', '상태 전이'
- `docs/spec-harness/implementations/F05-v4.1-admin-stock/db-schema.md` — V27이 만드는 테이블·인덱스와 재고 행 채우기
- `docs/spec-harness/implementations/F05-v4.1-admin-stock/adr.md` — ADR-L1(이력), ADR-L2(재고 멱등 키와 다시 판정)
- `docs/spec-harness/implementations/F05-v4.1-admin-stock/spec.md` — '플랫폼 요구', '## Clarifications'
- `docs/spec-harness/implementations/F05-v4.1-admin-stock/upstream/contract.md`, `docs/spec-harness/implementations/F05-v4.1-admin-stock/upstream/openapi.yaml` — 네 요청의 필드, 판정 순서, 오류 코드, 응답 모양
- `docs/spec-harness/implementations/F05-v4.1-admin-stock/plan.md` — '원칙 점검'(고칠 규칙 문서), '복잡도·예외 기록'
- `docs/conventions/package-structure.md`, `docs/conventions/persistence.md`, `docs/conventions/testing.md`, `docs/conventions/logging.md`
- `docs/conventions/exception.md`, `docs/conventions/optimistic-lock.md` — 유일 제약 위반을 도메인 예외로 바꾸고 처음부터 다시 판정하는 흐름의 규칙. 두 문서의 목록에는 아직 재고가 없고, 모든 step이 끝난 뒤 더한다. `optimistic-lock.md`의 "행을 잠근 뒤 읽는 값은 언제나 최신 커밋본이다"는 잠그기 전에 잠그지 않는 조회를 하지 않았을 때만 맞다
- `src/main/java/com/commerce/product/presentation/http/request/ProductWriteRequest.java`, `src/main/java/com/commerce/product/presentation/http/request/ProductListRequest.java` — `JsonNode`와 페이지 번호를 읽고 필드별 사유를 모으는 기존 방식
- `src/main/java/com/commerce/product/application/service/ProductService.java` — `BigInteger`로 건너뛸 수를 정하는 기존 페이지 나누기
- `src/main/java/com/commerce/order/application/usecase/CreateOrderUseCase.java`, `src/main/java/com/commerce/common/retry/ContentionRetry.java` — 겹쳐서 진 요청을 처음부터 다시 하는 기존 방식
- `src/main/java/com/commerce/order/infrastructure/persistence/OrderRepositoryAdapter.java` — 유일 제약 이름으로 위반을 가려 도메인 예외로 바꾸는 기존 방식
- `src/test/java/com/commerce/product/application/service/concurrency/ProductServiceConcurrencyTest.java` — 다른 트랜잭션이 잠금을 기다리는지 확인하는 기존 방식
- `src/test/java/com/commerce/cart/infrastructure/persistence/CartItemVersionDropMigrationIntegrationTest.java` — 마이그레이션 테스트의 모양
- `docs/spec-harness/implementations/F05-v4.1-admin-stock/common-handling-checks.md` — 공통 처리로 둔 예외를 적는 곳

## 검증 대상

- F05-SCN-001 재고 조회의 재고 수량과 품절 여부 (F05-FR-001, F05-FR-008, F05-SC-001)
- F05-SCN-002 입고로 늘린다 (F05-FR-002, F05-FR-010, F05-SC-001)
- F05-SCN-003 폐기로 줄이고, 모자라면 거부한다 (F05-FR-003, F05-SC-001, F05-SC-004)
- F05-SCN-004 재고 상한 (F05-FR-002, F05-SC-004)
- F05-SCN-005 변경 수량·메모·사유·재고 멱등 키의 입력 제약 (F05-FR-004)
- F05-SCN-006 같은 재고 멱등 키로 다시 오거나 동시에 온 같은 변경은 한 번만 반영된다 (F05-FR-005, F05-SC-003)
- F05-SCN-007 같은 재고 멱등 키로 다른 내용이 오면 거부한다 (F05-FR-005)
- 상품·방향·사유·변경 수량·메모 가운데 하나만 달라도 같은 내용이 아니다. 조정 +10에 묶인 재고 멱등 키로 조정 -10이 와도, 사유만 다른 늘리기가 와도 거부된다. 단위로 확인한다 (F05-FR-005)
- F05-SCN-009 이력 줄의 운영자·메모·바뀐 때와 페이지 나누기 (F05-FR-007, F05-SC-002)
- F05-SCN-010 이력의 순서와 덧셈 관계: 운영자의 변경 (F05-FR-007)
- F05-SCN-011 판매 중지 상품은 되고, 삭제하거나 없는 상품은 `PRODUCT_NOT_FOUND` (F05-FR-008)
- F05-SCN-013 늘리고 줄인 응답 뒤의 이력과 상품 상세 (F05-FR-010, F05-SC-001)
- F05-SCN-015 다시 보낸 변경과 새 재고 멱등 키의 변경: 서버 쪽 (F05-FR-005, F05-SC-003)
- F05-SCN-016 로그인과 권한 (F05-FR-012, F05-SC-005)
- F05-SCN-017 마이그레이션 뒤 옛 이력은 없고 재고 수량은 그대로다 (F05-FR-006)
- F05-SCN-018 운영자마다 재고 멱등 키가 따로다 (F05-FR-005)
- F05-SCN-019 겹친 입고 둘이 모두 반영된다: 입고끼리 (F05-FR-009, F05-SC-004)
- F05-SCN-023 거부를 받은 뒤의 재고 조회와 이력 조회: 서버 쪽 (F05-FR-002, F05-FR-003, F05-FR-005, F05-SC-004)
- P-SCN-001 변경 수량·메모·본문의 형식 오류 (F05-FR-004)
- P-SCN-002 재고 멱등 키의 길이 (F05-FR-004, F05-FR-005)
- P-SCN-003 대소문자만 다른 재고 멱등 키는 다른 키다 (F05-FR-005)
- P-SCN-004 경로의 상품 번호가 양의 정수가 아니면 `PRODUCT_NOT_FOUND` (F05-FR-008)
- P-SCN-005 거부 조건이 겹치면 판정 순서의 앞의 것으로 답한다 (F05-FR-004, F05-FR-005, F05-FR-008, F05-FR-012)
- P-SCN-006 재고를 한 번도 바꾸지 않은 상품의 겹친 입고와 줄이기 (F05-FR-002, F05-FR-003, F05-FR-009, P-FR-002)
- P-SCN-007 같은 재고 멱등 키로 다른 상품의 변경이 겹친다 (F05-SCN-007, P-FR-002)
- P-SCN-008 이력 저장이 실패하면 재고가 그대로고 같은 키로 다시 보낼 수 있다: 늘리기 (P-FR-001, F05-FR-005)
- P-SCN-014 상품 삭제와 입고가 겹친다 (F05-FR-008, F05-FR-009)
- P-SCN-015 64비트를 넘는 페이지 번호와, 읽는 동안 커밋된 변경 (F05-FR-007)
- P-SCN-019 같은 재고 멱등 키의 폐기가 재고를 0으로 만들며 겹쳐도 모두 200이다 (F05-SCN-006, P-FR-002)
- P-SCN-021 V27이 재고 행 없는 상품에만 0인 행을 채운다 (F05-FR-001, F05-FR-002)

## 구현 지시

1. 위 검증 대상을 테스트로 옮기는 것부터 한다. `verification.md`의 각 줄이 정한 방법(슬라이스·단위·통합·동시성·마이그레이션)과 값·경계를 그대로 쓴다.
2. `src/main/resources/db/migration/V27__record_every_stock_change.sql`을 `db-schema.md`대로 만든다. `tbl_stock_history`를 지우고 다시 만들며, 재고 행이 없는 상품(삭제한 상품 포함)에 수량 0·버전 0인 행을 넣는다.
3. domain을 `data-model.md`대로 만든다. `StockAdjustmentReason`을 `StockChangeReason`(계약의 값 일곱)으로 바꾸고, `StockRules`, `Stock.increaseByOperator`, `StockHistory`의 두 팩토리(`byOperator`·`byOrder`)와 같은 내용인지 답하는 메서드를 둔다. `byOperator`는 `StockRules`의 변경 수량과 메모 규칙도 검사한다. 두 팩토리의 검사(불변식 5·8), 재고 상한의 경계, `StockRules`의 메모 다듬기(줄바꿈은 떼지 않는다)와 길이 경계, 같은 내용인지는 단위 테스트로 확인한다.
4. `StockErrorCode`를 `architecture.md` '오류 코드'의 표대로 바꾼다. `OUT_OF_STOCK`은 `STOCK_NOT_ENOUGH`로 이름을 바꾸고, `INVALID_HISTORY_QUANTITY_CHANGE`는 지운다. 주문 생성이 재고 부족을 `ORDER_OUT_OF_STOCK`으로 바꾸는 것은 그대로다.
5. `StockHistoryRepository`와 adapter에 저장, 운영자와 재고 멱등 키로 찾기, 상품별 개수, 상품별 한 페이지를 둔다. 저장할 때 `uk_stock_history_operator_idempotency` 위반만 `DuplicateStockIdempotencyKeyException`으로 바꾼다. 위반이 커밋이 아니라 저장할 때 드러나는지 통합 테스트로 확인한다.
6. `AdminStockService`에 `getStock`·`change`·`getHistories`를 둔다. `change`는 '늘리기·줄이기 흐름'의 순서를 그대로 따르고, 받아들인 변경마다 INFO 로그를 남긴다. 두 조회는 `REPEATABLE READ` 읽기 전용 트랜잭션이다. 운영자의 이름은 `MemberRepository`에 더하는 회원 번호 목록 조회로 한 번에 읽는다.
7. `ChangeStockUseCase`가 `ContentionRetry`로 `change`를 부른다. `DuplicateStockIdempotencyKeyException`일 때만 다시 하고, 세 번 모두 지면 `STOCK_CONTENTION_EXHAUSTED`를 던진다.
8. `AdminStockController`와 `StockChangeRequest`·`StockHistoryPageRequest`를 '요청 읽기'의 순서대로 만든다. `ProductIdPath`에 틀린 번호를 `null`로 주는 읽기 메서드를 더한다. 응답 모양은 `upstream/openapi.yaml`과 같게 하고, 슬라이스 테스트로 필드 이름과 `null`까지 확인한다.
9. `AdminIncreaseStockService`·`AdminDecreaseStockService`·`AdminGetStockHistoryService`와 그것만 쓰던 요청·command·result를 지운다. 그 테스트가 확인하던 것 가운데 계약에 남는 것은 새 테스트로 옮긴다.
10. 아래 시나리오의 동시성 테스트는 요청이 실제로 겹친 것을 확인한 뒤 단언한다. 우연히 차례로 처리되면 틀린 구현도 통과하기 때문이다.
   - 같은 재고 멱등 키의 다른 상품 입고(P-SCN-007): 앞쪽을 이력 저장 직후 세우고, 뒤쪽이 이력의 유일 인덱스를 기다리는 것을 MySQL에서 확인한 뒤 앞쪽을 커밋한다.
   - 같은 재고 멱등 키의 폐기(P-SCN-019)와 같은 변경(F05-SCN-006): 앞쪽은 재고 행을 잠근 직후에 세우고, 뒤쪽이 그 잠금을 기다리는 것을 확인한 뒤 앞쪽을 이어서 실행한다.
   - 이력을 읽는 동안의 새 변경(P-SCN-015): 이력 조회를 전체 이력 수를 센 직후에 세우고, 다른 변경을 커밋한 뒤 이력 줄을 읽게 한다.
11. spec에 없는 예외를 만나거나 멈출 때(`status: blocked`)는 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 공통 처리로 두었으면 `docs/spec-harness/implementations/F05-v4.1-admin-stock/common-handling-checks.md`에 `- [ ]` 한 항목으로 어떤 상황인지와, 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 코드·테스트 이름·주석에 `F05-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: 코드 주석·테스트명에 spec 내부 ID를 남기지 않는다(`CLAUDE.md` '핵심 규칙'). 근거가 필요하면 문장으로 적는다.
- 하지 마라: `upstream/`과 루트 문서(`docs/api-spec.md`·`docs/db-schema.md`·`docs/architecture.md`·`docs/adr/`·`docs/conventions/`)를 고치는 것. 이유: 가져온 기능 spec은 읽기만 하고, 루트 문서는 모든 step이 끝난 뒤 한 번에 고친다.
- 하지 마라: `change`에서 재고 행을 잠그기 전에 DB를 읽는 것(상품이나 이력을 먼저 찾는 것, 권한을 다시 조회하는 것 포함). 이유: `REPEATABLE READ`는 잠그지 않는 첫 조회 때의 상태를 끝까지 보여 줘서, 기다리는 동안 앞 요청이 커밋한 이력을 보지 못하고 `STOCK_NOT_ENOUGH`로 답하게 된다.
- 하지 마라: 유일 제약에서 진 요청을 같은 트랜잭션 안에서 다시 판정하는 것. 이유: 예외가 난 트랜잭션은 롤백해야 하고, 그 트랜잭션에서는 이긴 이력이 보이지 않는다.
- 하지 마라: `int`나 `long`으로 줄인 뒤 변경 수량·상품 번호·페이지 번호의 범위를 확인하는 것. 이유: 4294967297이 `int`에서 1로 잘려 받아들여진다.
- 하지 마라: 주문의 재고 서비스(`DecreaseStockService`·`IncreaseStockService`)가 이력을 남기게 고치는 것. 이유: 다음 step이 한다.
- 하지 마라: 이미 적용된 V1~V26 스크립트를 고치는 것. 이유: Flyway checksum이 어긋나 이미 적용된 DB가 깨진다.
- 하지 마라: 동시성 테스트의 순서를 `Thread.sleep`으로 맞추는 것. 이유: 느린 환경에서 의도한 순서가 만들어지지 않아도 통과한다. `testing.md`의 결정론적 제어 패턴을 쓴다.

## Acceptance Criteria

```bash
test -f src/main/resources/db/migration/V27__record_every_stock_change.sql
# expect: 1
test -f src/main/java/com/commerce/stock/application/service/AdminIncreaseStockService.java
# expect: 1
test -f src/main/java/com/commerce/stock/application/service/AdminDecreaseStockService.java
# expect: 1
test -f src/main/java/com/commerce/stock/application/service/AdminGetStockHistoryService.java
# expect: 1
grep -rqE "StockAdjustmentReason|INVALID_HISTORY_QUANTITY_CHANGE" src
./gradlew test
./gradlew integrationTest
./gradlew concurrencyTest
./gradlew batchTest
```
