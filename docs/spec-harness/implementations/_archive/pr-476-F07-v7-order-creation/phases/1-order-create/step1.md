# Step 1 — order-create-contract

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

주문 생성을 가져온 계약대로 바꾼다. 마이그레이션(V22)으로 주문 경로와 진행 중 자리를 더하고, `Order`의 만드는 관문 하나가 불변식을 모두 검사하며 자리를 채운다. 본 금액 비교, 계약 이름의 오류 코드, 입력 제약의 `INVALID_REQUEST`, 합계 넘침을 넣고, 주문 때 장바구니를 비우지 않는다. 같은 회원의 진행 중 판정과 옛 주문 만료, 경합의 다시 판정은 다음 step이 한다.

## 관련 문서

> 구현 전에 **읽을** 문서. 확인할 대상은 아래 `## 검증 대상`에 적는다.

- `docs/spec-harness/implementations/F07-v7-order-creation/spec.md` — 이번 범위, 플랫폼 요구, Edge Cases, Clarifications
- `docs/spec-harness/implementations/F07-v7-order-creation/verification.md` — 시나리오마다 확인하는 방법, 늦게 반영되는 결과를 기다리는 시간
- `docs/spec-harness/implementations/F07-v7-order-creation/upstream/scenarios.md`·`docs/spec-harness/implementations/F07-v7-order-creation/upstream/contract.md`·`docs/spec-harness/implementations/F07-v7-order-creation/upstream/openapi.yaml` — 가져온 시나리오와 계약(읽기만)
- `docs/spec-harness/implementations/F07-v7-order-creation/data-model.md` — '용어', 'Order'(만드는 관문, 옛 생성 메서드 없앰, 한 회원에게 결제 전 주문 하나), '주문 생성의 판정', '주문 상태', '불변식'
- `docs/spec-harness/implementations/F07-v7-order-creation/db-schema.md` — V22 마이그레이션과 이미 있는 행
- `docs/spec-harness/implementations/F07-v7-order-creation/architecture.md` — '변경 대상'의 `OrderController`·`OrderCreateRequest`·`CreateOrderService`·`Order`·`Product`·`CartItemRemover` 줄, '데이터 흐름'의 주문 생성, '예외 및 실패 처리'
- `docs/spec-harness/implementations/F07-v7-order-creation/adr.md` — ADR-L1(재고 차감 위치), ADR-L4(합계 넘침)
- `docs/conventions/persistence.md` — 마이그레이션과 enum 매핑
- `docs/conventions/testing.md` — 테스트 종류와 픽스처

## 검증 대상

- F07-SCN-001 본 금액과 함께 주문하면 주문 번호, 같은 주문 금액, 결제 전 상태를 받고 결제 시작 금액이 주문 금액이다 (F07-FR-001, F07-FR-006)
- F07-SCN-003 다시 결제해도 재고가 더 줄지 않고 결제 시작 금액이 주문 금액이다 (F07-FR-002, F07-FR-006)
- F07-SCN-004 여러 상품을 주문하면 상품마다 주문 수량만큼 재고가 준다 (F07-FR-003)
- F07-SCN-005 재고가 모자라거나 재고 행이 없으면 `ORDER_OUT_OF_STOCK`이고 아무것도 바뀌지 않는다 (F07-FR-003, F07-FR-009)
- F07-SCN-006 서로 다른 회원들의 동시 주문 수량 합이 재고를 넘지 않는다 (F07-FR-003)
- F07-SCN-007 없는·삭제된·판매 중지 상품은 `ORDER_PRODUCT_NOT_ORDERABLE` (F07-FR-004, F07-FR-009)
- F07-SCN-008 재고가 남은 품절 상태 상품은 `ORDER_OUT_OF_STOCK` (F07-FR-004, F07-FR-009)
- F07-SCN-009 주문 뒤 판매 중지·품절·삭제된 상품의 주문도 만료 시점 전이면 결제 완료가 된다 (F07-FR-004)
- F07-SCN-010 가격이 올랐거나 내렸으면 `ORDER_AMOUNT_CHANGED`이고 아무것도 바뀌지 않는다 (F07-FR-005, F07-FR-009)
- F07-SCN-011 거부된 뒤 바뀐 금액으로 다시 보내면 주문이 만들어진다 (F07-FR-005)
- F07-SCN-012 여러 상품 가격이 바뀌어도 합계가 본 금액과 같으면 주문이 만들어진다 (F07-FR-005)
- F07-SCN-013 주문 뒤 가격이 바뀌어도 결제 금액과 일부 취소의 환불 금액은 처음 주문 금액 기준이다 (F07-FR-006)
- F07-SCN-014 같은 키·같은 내용으로 다시 보내면 가격·판매 상태가 바뀌었거나 상품 순서가 달라도 같은 주문이다 (F07-FR-007)
- F07-SCN-015 결제 완료·취소 주문에 묶인 키로 다시 보내면 그 주문을 지금 상태로 받는다 (F07-FR-007)
- F07-SCN-017 묶인 키에 다른 상품·수량·본 금액·주문 경로면 `ORDER_IDEMPOTENCY_KEY_CONFLICT` (F07-FR-007, F07-FR-009)
- F07-SCN-018 재고 부족으로 거부된 키로 재고가 생긴 뒤 다시 보내면 주문이 만들어진다 (F07-FR-007)
- F07-SCN-019 중 주문 생성의 입력 제약을 어기면 `INVALID_REQUEST`이고 수량 1과 99는 만들어진다 (F07-FR-008, F07-FR-009). 포기의 입력 제약은 phase 2가 본다
- F07-SCN-029 주문 직후 장바구니가 그대로다 (F07-FR-014)
- F07-SCN-030 로그인하지 않은 주문 생성은 `UNAUTHORIZED`이고 재고가 그대로다 (F07-FR-015, F07-FR-009)
- F07-SCN-031 중 다른 회원의 주문에 묶인 키로 보내면 자기 주문이 새로 만들어지고 다른 회원의 주문이 응답에 없다 (F07-FR-007, F07-FR-015). 동시성 부분은 다음 step이 본다
- F07-SCN-032 응답을 받지 못한 뒤 같은 키로 다시 보내면 처음 주문을 받는다 (F07-FR-007)
- F07-SCN-052 장바구니에 없는 상품을 장바구니 주문으로 보내도 만들어진다 (F07-FR-001)
- P-SCN-009 합계가 `int`를 넘으면 `INTERNAL_ERROR`이고 아무것도 바뀌지 않으며, `int`를 넘는 본 금액은 합계가 넘치지 않으면 `ORDER_AMOUNT_CHANGED` (F07-FR-001, ADR-L4)
- P-SCN-010 마이그레이션이 지금 스키마 위에서 적용되고 기존 주문은 `DIRECT`, 회원마다 가장 최근 결제 전 주문만 자리를 쥔다 (F07-FR-001, F07-FR-013)
- P-SCN-011 서로 다른 회원들이 같은 상품 여럿을 다른 순서로 동시에 주문해도 서버 오류가 없다 (F07-FR-003)
- P-SCN-014 중 주문 생성은 계약의 오류 코드로만 답한다 (F07-FR-001 ~ F07-FR-018)
- P-SCN-019 중 `Idempotency-Key`가 없거나 1~64자가 아닌 주문 생성은 `INVALID_REQUEST` (F07-FR-007, F07-FR-008)
- 기존 결제·환불·만료 흐름의 동작 유지. 기존 API 통합·배치 테스트가 그대로 통과한다

## 구현 지시

1. 검증 대상의 시나리오를 먼저 테스트로 옮긴다. 시나리오와 `docs/spec-harness/implementations/F07-v7-order-creation/verification.md`가 적은 값·경계·확인 방법을 그대로 쓰고, 기존 테스트 구조에 맞춰 둔다. 동시성 시나리오는 실제 DB를 쓰는 동시성 테스트(`./gradlew concurrencyTest`)로 실제 경합을 일으켜 확인한다. 대역으로 바꾼 단위 테스트만으로 통과시키지 않는다(`docs/conventions/testing.md`).
   진행 중인 주문 조회 API는 phase `2-in-progress-abandon`에서 생긴다. 이 phase의 시나리오가 "진행 중인 주문 조회가 그대로다"로 확인하라는 부분은 DB에서 그 회원의 진행 중 자리를 쥔 주문으로 확인하고, 조회 응답으로 다시 보는 것은 phase 2 step 1이 맡는다.
2. `docs/spec-harness/implementations/F07-v7-order-creation/db-schema.md`의 V22를 Flyway 마이그레이션 `V22__add_order_source_and_in_progress_slot.sql`로 더한다. 이미 있는 행을 채우는 것은 마이그레이션 테스트로 본다.
3. `OrderSource`(`CART`·`DIRECT`)를 더하고 `Order`에 주문 경로와 진행 중 자리(`in_progress_member_id`)를 더한다. 만드는 관문 `Order.create(memberId, idempotencyKey, orderSource, lines, expectedAmount)` 하나가 `docs/spec-harness/implementations/F07-v7-order-creation/data-model.md` 'Order'의 불변식을 모두 검사하고 자리를 채운다. 옛 `Order.create` 둘은 지운다. `addOrderItem`·`OrderItem.of`는 관문 안에서만 부르고, 바깥에서 부를 수 없게 private이나 package-private으로 좁힌다. 결제 전을 떠나는 전이(`completePayment`·`cancelBeforePayment`)가 자리를 비운다. 같은 내용인지(`matchesCreateRequest`)와 진행 중인지(`isInProgress`)는 `Order`가 답한다.
4. `Product`에 `isOrderable()`·`isSoldOut()`을 더한다.
5. `OrderController`·`OrderCreateRequest`가 본 금액(64비트, `IntegerTokenDeserializers.ForLong`)과 주문 경로를 받고, 계약 '입력 제약'을 어긴 요청을 모두 `INVALID_REQUEST`로 답한다. `Idempotency-Key`가 없거나 1~64자가 아닌 것도 같다.
6. `CreateOrderService`는 `docs/spec-harness/implementations/F07-v7-order-creation/data-model.md` '주문 생성의 판정' 표의 순서대로 판정한다. 진행 중 판정(4번)과 자리를 쥔 옛 주문의 만료 처리는 다음 step이 넣으므로 이 step에서는 두지 않는다. 오류 코드는 계약의 이름(`OrderErrorCode`)으로 낸다.
7. Redis 선점(`OrderIdempotencyStore`)과 그 거부 코드는 step 2가 지우므로 이 step에서는 건드리지 않는다. 이 step의 P-SCN-014는 동시 요청이 필요 없는 경로로 확인한다.
   주문 생성이 장바구니를 비우지 않게 하고 `CartItemRemover`(`src/main/java/com/commerce/order/application/port/CartItemRemover.java`)와 `CartItemRemoverAdapter`(`src/main/java/com/commerce/cart/infrastructure/persistence/CartItemRemoverAdapter.java`)를 지운다.
8. 옛 생성 메서드나 `addOrderItem`·`OrderItem.of`를 부르는 모든 테스트·픽스처와 동시성 실험 서비스(`OrderCreateConcurrencyService`)를 새 관문으로 바꾼다. 어떤 길(관문, `CreateOrderUseCase`, 서비스)로 만들든 한 회원에게 결제 전 주문을 둘 이상 남기는 기존 테스트는 모두 고친다. `OrderCreateUseCaseIdempotencyTest`의 대소문자·악센트만 다른 키 테스트, `OrderCreateUseCaseConcurrencyTest`의 대소문자만 다른 키 동시 요청 테스트, `OrderApplicationServiceIntegrationTest`의 재고가 돌아오면 다시 주문하는 테스트가 여기에 든다. 각 테스트가 확인하던 것은 살린다. 차례로 보내는 테스트는 앞 주문을 결제 완료나 취소로 내보낸 뒤 다음 주문을 보내고(재고가 돌아오면 다시 주문하는 테스트는 앞 주문을 취소하면 그 재고가 돌아와 "재고 부족" 거부를 볼 수 없으므로 결제 완료로 내보낸다), 동시 테스트는 이 step에서 주문이 하나만 만들어지는지까지 단언하고, 진 쪽이 `ORDER_IN_PROGRESS`를 받는지는 그 판정을 넣는 step 2에서 더한다. 회원을 나누는 것은 그 테스트가 회원별 동작을 확인하지 않을 때만 쓴다. 자리를 채우지 않고 주문을 만드는 입구를 테스트용으로도 두지 않는다. 실험 서비스와 픽스처의 주문 경로는 `DIRECT`, 키는 새 UUID, 본 금액은 계산한 합계다.
9. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 이 작업은 주문·결제·재고, 곧 돈과 재고가 오가는 흐름이라 설계(`docs/spec-harness/implementations/F07-v7-order-creation/architecture.md`의 '예외 및 실패 처리', `docs/spec-harness/implementations/F07-v7-order-creation/data-model.md`)에 없는 예외를 찾으면 공통 처리로 두지 말고 `status: blocked`로 끝내 상황을 보고한다.

## 주의사항

- 하지 마라: 결제사 호출을 트랜잭션 안에서 하는 것. 이유: `docs/spec-harness/implementations/F07-v7-order-creation/plan.md` '원칙 점검'의 트랜잭션 경계.
- 하지 마라: `@Transactional` 메서드 안에서 낙관 락 충돌이나 유일 제약 위반을 잡아 다시 시도하는 것. 이유: 첫 충돌로 트랜잭션이 롤백만 할 수 있는 상태가 돼 다시 시도가 모두 실패한다. 다시 판정은 트랜잭션 밖 usecase의 `ContentionRetry`가 한다(`docs/conventions/optimistic-lock.md`).
- 하지 마라: application 계층에서 `jakarta.persistence` 예외를 참조하거나 서비스에서 `EntityManager.flush()`를 직접 부르는 것. 이유: `docs/conventions/exception.md` '예외의 노출 범위'와 `docs/conventions/package-structure.md`. 먼저 DB에 써야 하는 저장은 저장 port의 `saveChecked`로 한다.
- 하지 마라: `docs/spec-harness/implementations/F07-v7-order-creation/upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드·테스트 이름·주석에 `F07-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: spec은 작업 뒤 `_archive`로 옮겨져 ID가 뜻을 잃는다(`CLAUDE.md` 핵심 규칙 4). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 실제 토스 API를 부르거나 `.env*`의 값을 읽어 로그·출력에 내는 것. 이유: 실제 결제사 호출은 사용자에게 먼저 물어야 하고, 비밀 값은 화면·로그에 내지 않는다.
- 하지 마라: spec 문서와 지금 코드가 어긋날 때 한쪽을 골라 메우는 것. 이유: 주문·결제는 위험영역이라 가정으로 메우지 않는다. `status: blocked`로 끝내고 어긋난 곳을 보고한다.
- 하지 마라: 진행 중 자리를 서비스에서 직접 쓰거나 비우는 것. 이유: 자리는 만드는 관문과 결제 전을 떠나는 전이 메서드 안에서만 바뀐다(`docs/spec-harness/implementations/F07-v7-order-creation/data-model.md` '불변식').
- 하지 마라: 본 금액을 저장하는 것. 이유: 본 금액은 비교에만 쓴다(`docs/spec-harness/implementations/F07-v7-order-creation/data-model.md`).
- 하지 마라: 이미 머지된 마이그레이션 파일을 고치는 것. 이유: `docs/conventions/persistence.md`.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew batchTest
./gradlew concurrencyTest
# expect: 1
test -f src/main/java/com/commerce/order/application/port/CartItemRemover.java
# expect: 1
test -f src/main/java/com/commerce/cart/infrastructure/persistence/CartItemRemoverAdapter.java
test -f src/main/resources/db/migration/V22__add_order_source_and_in_progress_slot.sql
```
