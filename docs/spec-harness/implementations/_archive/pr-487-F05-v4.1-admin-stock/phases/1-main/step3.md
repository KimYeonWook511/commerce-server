# Step 3 — order-stock-history

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

주문 생성·주문 만료·기존 주문 포기·주문 취소가 바꾼 재고도 같은 트랜잭션에서 이력으로 남긴다. 재고가 바뀌는 조건과 수량, 응답은 그대로다.

## 관련 문서

- `docs/spec-harness/implementations/F05-v4.1-admin-stock/verification.md` — 머리의 확인 방법과, 아래 `## 검증 대상`에 적은 번호의 줄, 표 아래의 기존 주문 테스트에 관한 문장
- `docs/spec-harness/implementations/F05-v4.1-admin-stock/architecture.md` — '바뀌는 것'의 주문·outbox 줄, '주문이 재고를 바꾸는 흐름'
- `docs/spec-harness/implementations/F05-v4.1-admin-stock/data-model.md` — '불변식', '상태 전이'
- `docs/spec-harness/implementations/F05-v4.1-admin-stock/adr.md` — ADR-L1, ADR-L3(주문 생성), ADR-L4(주문 취소)
- `docs/spec-harness/implementations/F05-v4.1-admin-stock/spec.md` — '플랫폼 요구'의 P-FR-001·P-FR-003
- `docs/spec-harness/implementations/F05-v4.1-admin-stock/plan.md` — '복잡도·예외 기록'
- `docs/conventions/package-structure.md`, `docs/conventions/exception.md`, `docs/conventions/optimistic-lock.md`, `docs/conventions/testing.md`, `docs/conventions/logging.md`
- `src/main/java/com/commerce/order/application/service/CreateOrderService.java`, `src/main/java/com/commerce/order/application/service/AbandonOrderService.java`, `src/main/java/com/commerce/order/application/service/CancelPaidOrderService.java` — 재고 서비스를 부르는 자리
- `src/main/java/com/commerce/outbox/stock/presentation/consumer/StockRestoreKafkaEventConsumer.java`, `src/main/java/com/commerce/outbox/stock/application/payload/StockRestoreRequestedPayload.java`, `src/main/java/com/commerce/outbox/stock/application/service/StockRestoreOutboxConsumeService.java` — 재고 복구 메시지
- `src/main/java/com/commerce/order/application/service/OrderCreateConcurrencyService.java`, `src/main/java/com/commerce/stock/application/service/StockDecreaseConcurrencyService.java` — 잠금 방식을 비교하는 실험용 코드
- `src/test/java/com/commerce/order/application/usecase/concurrency/AbandonOrderUseCaseConcurrencyTest.java`, `src/test/java/com/commerce/outbox/stock/application/service/concurrency/StockRestoreOutboxConsumeServiceConcurrencyTest.java` — 주문과 재고 복구를 겹치는 기존 방식
- `docs/spec-harness/implementations/F05-v4.1-admin-stock/common-handling-checks.md` — 공통 처리로 둔 예외를 적는 곳

## 검증 대상

- F05-SCN-008 운영자와 주문의 변경 일곱이 차례로 이력에 남는다 (F05-FR-006, F05-FR-007, F05-SC-002)
- F05-SCN-012 재고 3에서 주문 수량 2인 주문 생성과 폐기 2가 겹치면 하나만 받아들여진다 (F05-FR-009, F05-SC-004)
- F05-SCN-019 주문 취소로 돌아오는 재고와 입고가 재고 상한에서 겹친다: 주문 취소와 입고 (F05-FR-009, F05-SC-004)
- P-SCN-008 이력 저장이 실패하면 함께 롤백된다: 주문 생성·주문 취소·기존 주문 포기·재고 복구 메시지 (P-FR-001)
- P-SCN-009 재고 복구 메시지가 두 번 와도 재고와 이력은 한 번이다 (P-FR-001, F05-FR-006)
- P-SCN-010 여러 변경이 섞여 겹쳐도 이력의 수·덧셈 관계·지금 재고 수량이 맞는다 (F05-FR-006, F05-FR-009, F05-SCN-010)
- P-SCN-011 상품이 둘인 주문의 이력과, 거부되거나 다시 온 주문 생성 (F05-FR-006, P-FR-003)
- P-SCN-012 나눠 취소한 주문의 이력과, 다시 온 취소 (F05-FR-006, P-FR-003)
- P-SCN-013 삭제한 상품의 주문이 취소·만료·포기돼도 재고가 돌아오고 이력이 남는다 (F05-FR-008, P-FR-003)
- P-SCN-017 이 작업 전에 만들어진 재고 복구 메시지도 처리된다 (P-FR-001, P-FR-003)
- 주문 번호가 없는 재고 복구 메시지는 재고와 이력을 바꾸지 않고 다시 시도하지 않는 오류가 된다. 단위로 확인한다 (P-FR-001)
- P-SCN-022 두 상품을 반대 순서로 담은 두 주문이 겹쳐도 데드락이 없다 (F05-FR-009, P-FR-003)
- 주문 생성·만료·취소와 기존 주문 포기의 기존 테스트가 기대하는 응답·재고 수량·주문 상태를 바꾸지 않고 통과한다 (P-FR-003)

## 구현 지시

1. 위 검증 대상을 테스트로 옮기는 것부터 한다. `verification.md`의 각 줄이 정한 방법(슬라이스·단위·통합·동시성·마이그레이션)과 값·경계를 그대로 쓴다.
2. `DecreaseStockService`가 주문 번호를, `IncreaseStockService`가 주문 번호와 사유를 받아, 잠근 재고 행을 바꾼 뒤 `StockHistory.byOrder`로 만든 이력을 같은 트랜잭션에서 저장한다.
3. `CreateOrderService`는 `ORDER_CREATED`, `AbandonOrderService`는 `ORDER_ABANDONED`, `CancelPaidOrderService`는 `ORDER_CANCELED` 이력이 남게 부른다. 부르는 자리와 순서, 상품 번호 순으로 잠그는 것은 그대로 둔다.
4. `StockRestoreConsumeCommand`에 주문 번호를 더하고 `StockRestoreKafkaEventConsumer`가 메시지의 주문 번호를 넘긴다. 주문 번호가 없는 메시지는 품목이 틀린 메시지처럼 `KafkaConsumeNonRetryableException`으로 다룬다. `StockRestoreOutboxConsumeService`는 `ORDER_EXPIRED` 이력을 남긴다.
5. `StockDecreaseConcurrencyService`에 비관적 락으로 차감하는 메서드를 더하고, `OrderCreateConcurrencyService`가 `DecreaseStockService` 대신 그것을 부르게 한다. 이 두 클래스와 `DecreaseStockBatchService`는 이력을 남기지 않는다.
6. `verification.md`가 두 순서를 모두 만들라고 한 동시성 시나리오는 순서마다 테스트를 하나씩 둔다. 먼저 처리될 쪽이 재고 행을 잠근 것과 뒤쪽이 그 잠금을 기다리는 것을 확인한 뒤 먼저 처리될 쪽을 커밋한다. 두 상품을 반대 순서로 담은 두 주문(P-SCN-022)도 첫 주문은 첫 재고 행을 잠근 직후에 세우고, 둘째 주문이 기다리는 것을 확인한 뒤 첫 주문을 이어서 실행한다.
7. 바뀐 시그니처를 쓰는 기존 테스트를 고친다.
8. spec에 없는 예외를 만나거나 멈출 때(`status: blocked`)는 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 공통 처리로 두었으면 `docs/spec-harness/implementations/F05-v4.1-admin-stock/common-handling-checks.md`에 `- [ ]` 한 항목으로 어떤 상황인지와, 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 코드·테스트 이름·주석에 `F05-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: 코드 주석·테스트명에 spec 내부 ID를 남기지 않는다(`CLAUDE.md` '핵심 규칙'). 근거가 필요하면 문장으로 적는다.
- 하지 마라: `upstream/`과 루트 문서(`docs/api-spec.md`·`docs/db-schema.md`·`docs/architecture.md`·`docs/adr/`·`docs/conventions/`)를 고치는 것. 이유: 가져온 기능 spec은 읽기만 하고, 루트 문서는 모든 step이 끝난 뒤 한 번에 고친다.
- 하지 마라: `CancelPaidOrderService`에서 재고를 돌려놓는 것과 주문 저장의 순서를 바꾸는 것. 이유: 이 작업은 주문 흐름을 이력에 필요한 만큼만 고친다.
- 하지 마라: 이력을 이벤트나 커밋 뒤의 별도 트랜잭션으로 저장하는 것. 이유: 사이에 서버가 죽으면 재고만 바뀌고 이력이 빠진다.
- 하지 마라: 주문으로 돌아오는 재고에 재고 상한을 따지는 것. 이유: 계약이 운영자의 늘리기에만 상한을 두었고, 따지면 취소된 주문의 재고가 돌아오지 못한다.
- 하지 마라: 기존 주문 테스트의 기대값을 바꾸는 것. 이유: 이력을 더한 뒤에도 주문 쪽 동작이 같다는 것을 그 테스트로 확인한다.
- 하지 마라: 동시성 테스트의 순서를 `Thread.sleep`으로 맞추는 것. 이유: 느린 환경에서 의도한 순서가 만들어지지 않아도 통과한다. `testing.md`의 결정론적 제어 패턴을 쓴다.

## Acceptance Criteria

```bash
# expect: 1
grep -q "DecreaseStockService" src/main/java/com/commerce/order/application/service/OrderCreateConcurrencyService.java
./gradlew test
./gradlew integrationTest
./gradlew concurrencyTest
./gradlew batchTest
```
