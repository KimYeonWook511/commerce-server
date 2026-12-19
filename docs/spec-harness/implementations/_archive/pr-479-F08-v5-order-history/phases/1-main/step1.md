# Step 1 — order-history-contract

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

주문 목록(`GET /orders`)과 주문 상세(`GET /orders/{orderId}`)를 가져온 계약대로 바꾼다. 주문 내역 구분과 환불 요약을 조회할 때 계산하고, 목록은 보일 만한 결제 시도가 있는 주문을 결제 테이블에서 골라 나눠 읽으며(V23 인덱스), 입력 제약을 어긴 요청을 `INVALID_REQUEST`로 거부한다. 겹친 쓰기와의 동시성 확인은 step 2, 진행 중인 주문 조회의 시계는 step 3이 한다.

## 관련 문서

> 구현 전에 **읽을** 문서. 확인할 대상은 아래 `## 검증 대상`에 적는다.

- `docs/spec-harness/implementations/F08-v5-order-history/spec.md` — 이번 범위, Clarifications(정한 것과 근거)
- `docs/spec-harness/implementations/F08-v5-order-history/verification.md` — 시나리오마다 확인하는 방법과 테스트 환경
- `docs/spec-harness/implementations/F08-v5-order-history/upstream/contract.md`·`docs/spec-harness/implementations/F08-v5-order-history/upstream/openapi.yaml`·`docs/spec-harness/implementations/F08-v5-order-history/upstream/scenarios.md` — 가져온 계약과 시나리오(읽기만). 구분 표, 환불 요약, 입력 제약, 오류 표, 응답 필드
- `docs/spec-harness/implementations/F08-v5-order-history/data-model.md` — '용어'(구분, 보일 만한 결제 시도, 환불 완료, 환불 요약, 품목 순서, 주문한 때), 'Order', '기대는 불변식'
- `docs/spec-harness/implementations/F08-v5-order-history/architecture.md` — '바뀌는 것', '목록 흐름', '주문 상세 흐름', '쿼리 수', '의존 방향'
- `docs/spec-harness/implementations/F08-v5-order-history/db-schema.md` — V23 인덱스
- `docs/spec-harness/implementations/F08-v5-order-history/adr.md` — ADR-L1, ADR-L2
- `docs/spec-harness/implementations/F08-v5-order-history/common-handling-checks.md` — 공통 처리로 둔 예외를 적는 곳
- `docs/conventions/package-structure.md`·`docs/conventions/exception.md`·`docs/conventions/persistence.md`·`docs/conventions/testing.md`·`docs/conventions/logging.md`

## 검증 대상

- F08-SCN-001 결제 완료인 주문이 결제 완료로 보이고 주문 번호, 시간대가 붙은 주문한 때, 첫 품목의 상품 이름, 품목 수, 주문 금액이 있다 (F08-FR-001, F08-FR-002)
- F08-SCN-002 결제를 시작하지 않았거나 결제 대기·실패·중단 시도뿐인 주문은 만료·포기로 취소된 뒤에도 목록과 상세에 보이지 않는다 (F08-FR-002, F08-FR-007)
- F08-SCN-003 확인 중인 시도가 있으면 앞 시도와 결제 기한에 상관없이 확인 중이다 (F08-FR-002)
- F08-SCN-004 확인 중이던 결제가 확정되면 결제 완료·결제 불성립·보이지 않음으로 바뀐다 (F08-FR-002)
- F08-SCN-005 일부 취소는 결제 완료로 남고 취소된 수량이 늘며, 모두 취소하면 전부 취소다 (F08-FR-002, F08-FR-003)
- F08-SCN-006 받아들이지 않음 시도가 있고 완료·확인 중이 없으면 결제 불성립이다 (F08-FR-002)
- F08-SCN-007 실패·중단에서 승인이 드러나 받아들이지 않음이 되면 결제 불성립으로 보인다 (F08-FR-002, F08-FR-004)
- F08-SCN-008 취소 환불의 금액과 진행 중·완료, 취소하지 않은 주문은 취소 환불이 `null` (F08-FR-004)
- F08-SCN-009 불성립 환불이 두 시도의 돌려줄 금액 합이고, 받아들이지 않음 시도가 없으면 `null` (F08-FR-004)
- F08-SCN-010 취소 환불과 불성립 환불이 따로 있고 서로의 금액에 들어가지 않는다 (F08-FR-004)
- F08-SCN-011 운영자 환불 대상이 든 환불 요약은 진행 중이고, 운영자 환불로 완료되면 다음 조회부터 완료다 (F08-FR-002, F08-FR-004)
- F08-SCN-014 중 서버 부분: 품목을 싣지 않은 취소 뒤 목록과 상세가 전부 취소다 (F08-FR-005)
- F08-SCN-015 중 서버 부분: 결제 완료가 아닌 주문의 취소를 기존 취소 테스트가 그대로 거절한다 (F08-FR-005)
- F08-SCN-017 주문 뒤 상품 이름 변경·판매 중지·삭제·가격 변경에도 바뀐 이름과 처음 단가가 보인다 (F08-FR-006)
- F08-SCN-018 로그인하지 않은 조회는 입력 제약을 어겨도 로그인 필요 응답이다 (F08-FR-007)
- F08-SCN-019 다른 회원의 주문이 목록에 없고, 남의 주문·보이지 않는 자기 주문·없는 주문의 상세가 같은 응답이다 (F08-FR-007)
- F08-SCN-020 승인 요청·결제 상태 조회 응답 뒤 목록과 상세가 그 결과를 보인다 (F08-FR-002, F08-FR-008)
- F08-SCN-021 취소 응답 뒤 목록과 상세가 그 취소를 보인다 (F08-FR-008)
- F08-SCN-022 나눠 조회하는 동안 주문이 생기거나 사라져도 계속 보이던 주문이 빠지거나 두 번 나오지 않는다 (F08-FR-001, F08-FR-009)
- F08-SCN-023 보이지 않는 주문이 끼어 있어도 더 있으면 요청한 개수만큼 온다 (F08-FR-009)
- F08-SCN-024 로그인한 회원의 입력 제약 위반은 `INVALID_REQUEST`다 (F08-FR-009)
- F08-SCN-025 시도가 여럿인 주문이 한 번만 나오고(페이지 경계 포함) 결제 번호와 시도마다의 결과가 응답에 없다 (F08-FR-010)
- F08-SCN-026 주문 상세의 품목이 주문 생성에 실린 순서로 나오고, 같은 주문 멱등 키로 순서를 바꿔 다시 보냈어도 처음 주문 생성의 순서다 (F08-FR-001, F08-FR-003)
- P-SCN-002 목록·상세의 쿼리 수가 데이터 수와 상관없이 같다 (F08-FR-001, F08-FR-003)
- 기존 주문 생성·결제·취소·환불·만료 흐름의 동작 유지. 기존 테스트가 새 응답 필드에 맞춰 그대로 통과한다

## 구현 지시

1. 검증 대상의 시나리오를 먼저 테스트로 옮긴다. 시나리오와 `docs/spec-harness/implementations/F08-v5-order-history/verification.md`가 적은 값·경계·확인 방법을 그대로 쓰고, 기존 테스트 구조에 맞춰 둔다. 결제 시도 상태는 `FakePaymentGateway`의 승인 결과와 결제 상태 조회로, 환불 완료·운영자 환불 대상은 환불 처리(발송 배치·대사·운영자 환불)를 직접 불러 만든다. 결제 기한은 테스트 시계를 옮겨 넘긴다. 쿼리 수는 기존 `OrderQueryServiceIntegrationTest`처럼 Hibernate Statistics로 잰다.
2. Flyway `V23__add_payment_member_order_index.sql`로 `tbl_payment`에 `idx_payment_member_order (member_id, order_id, status)`를 더한다(`db-schema.md`).
3. order 도메인에 `OrderHistoryStatus`(`PENDING`·`PAID`·`CANCELED`·`REJECTED`)와 `OrderHistoryStatus.of(주문 상태, 확인 중 시도가 있는지, SUCCEEDED 시도가 있는지, REJECTED 시도가 있는지)`를 둔다. 계약 '상태값'의 표를 위에서부터 따지고, 어느 줄에도 걸리지 않으면 구분이 없다(빈 `Optional` 등). 환불 요약은 `OrderRefundSummary.of(금액, 합칠 환불 행 수, 완료가 아닌 환불 행이 있는지)`로 두고, 행이 0이면 요약이 없다. 둘 다 payment 타입을 받지 않는다.
4. payment 도메인 `RefundStatus`에 `isCompleted()`(`SUCCEEDED`만 참)를 더한다.
5. order application port `OrderPaymentReader`를 `OrderHistoryPaymentReader`로 바꾼다. 두 일을 한다: 회원의 보일 만한 시도가 있는 주문 번호를, `cursor`보다 작은 것 가운데 큰 것부터 주문 번호마다 한 번만 세어 `limit`(목록은 `size + 1`)개 읽기, 주문 번호들의 결제 사실(확인 중·SUCCEEDED·REJECTED 시도가 있는지, 취소 환불과 불성립 환불 각각의 금액·환불 행 수·완료가 아닌 환불 행이 있는지) 읽기. payment infrastructure의 `OrderHistoryPaymentReaderAdapter`가 구현한다. 보일 만한 상태 집합과 세 사실은 `PaymentStatus`(`isPending()`, `SUCCEEDED`, `REJECTED`)에서 adapter 한 곳에서 만들어 쿼리 인자로 넘기고, 완료가 아닌 환불 상태는 `RefundStatus.isCompleted()`로 만든다. 환불 행 수는 완료된 행도 센다. 금액은 `refund_opened_amount` 합이다(`data-model.md` '용어').
6. `OrderQueryService`의 목록·상세를 `architecture.md` '목록 흐름'·'주문 상세 흐름' 그대로 만든다. 두 메서드는 `@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)`다. 목록의 주문은 주문 번호와 회원 번호를 함께 조건으로 읽는다. 구분이 없는 주문은 목록에서 빼고 상세는 `ORDER_NOT_FOUND`로 답하며, 둘 다 ERROR 로그를 주문 번호·회원 번호와 함께 남긴다. 보일 만한 시도가 없는 주문의 상세는 로그 없이 `ORDER_NOT_FOUND`다. `unpayableByOrderId`는 지운다.
7. application dto를 계약의 필드로 바꾼다: 목록 `orders`·`nextCursor`, 항목 `orderId`·`orderedAt`(`OffsetDateTime`, 서버 기본 시간대)·`totalPrice`·`productName`·`itemCount`·`historyStatus`·`cancelRefund`·`rejectedRefund`, 상세는 여기에 `items[]`(`orderItemId`·`productId`·`productName`·`unitPrice`·`quantity`·`cancelledQuantity`). 옛 필드(주문 상태·마지막 결제 시도 상태·결제 정보)는 남기지 않는다.
8. `OrderController`는 `cursor`·`size`·`orderId`를 문자열로 받아 직접 읽는다. `cursor`는 선택·양의 정수, `size`는 선택·1~50·기본 20, `orderId`는 양의 정수이고, 어기거나 비었거나 숫자가 아니면 `INVALID_REQUEST`다. 기존 `positiveOrderId` 방식을 따른다.
9. `OrderPaymentResult`·`OrderPaymentStatus`·`OrderRefundStatus`·`OrderPaymentSummary`·`OrderPaymentReader`·`OrderPaymentReaderAdapter`와 `findLatestByOrderIds` 쿼리를 지운다. 이것들이나 옛 응답 필드를 쓰는 테스트는 새 응답에 맞게 고치되, 각 테스트가 확인하던 것은 살린다.
10. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 멈출 때(`status: blocked`)도 그 절을 따른다. 공통 처리로 두었으면 `docs/spec-harness/implementations/F08-v5-order-history/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: order application·domain에서 `Payment`·`Refund`·`PaymentStatus`·`RefundStatus`를 참조하는 것. 이유: 주문 내역 조회 경로는 port가 주는 사실만 받는다(`architecture.md` '의존 방향', `docs/conventions/package-structure.md`).
- 하지 마라: 보일 만한 상태 이름이나 환불 완료 상태를 JPQL 문자열에 적는 것. 이유: 확인 중 상태가 바뀌면 목록과 상세가 같은 주문을 다르게 보게 된다. 집합은 adapter에서 `PaymentStatus`·`RefundStatus`로 만들어 넘긴다.
- 하지 마라: 조회에서 잠그며 읽는 것(`FOR UPDATE`)이나 트랜잭션을 나눠 읽는 것. 이유: 응답 하나의 값은 한 스냅샷에서 읽어야 하고 조회가 취소·결제 완료와 서로 기다리면 안 된다(ADR-L2).
- 하지 마라: 주문을 먼저 나눠 읽은 뒤 보이지 않는 주문을 걸러 개수를 채우는 것. 이유: 한 번 조회의 쿼리 수가 정해지지 않는다(ADR-L1, P-SCN-002).
- 하지 마라: `refund_succeeded_amount`로 환불 요약 상태를 정하는 것. 이유: 상태는 환불 행으로 정한다(`spec.md` Clarifications).
- 하지 마라: `OrderCancelRefundStatus`·`RefundRetryResult`를 `isCompleted()`로 바꾸는 것. 이유: 이번 범위 밖이다(`architecture.md` '의존 방향').
- 하지 마라: `docs/spec-harness/implementations/F08-v5-order-history/upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드·테스트 이름·주석에 `F08-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: `CLAUDE.md` 핵심 규칙 4. 근거가 필요하면 문장으로 적는다.
- 하지 마라: 실제 토스 API를 부르거나 `.env*`의 값을 읽어 로그·출력에 내는 것. 이유: 실제 결제사 호출은 사용자에게 먼저 물어야 하고, 비밀 값은 내지 않는다.
- 하지 마라: spec 문서와 지금 코드가 어긋날 때 한쪽을 골라 메우는 것. 이유: 결제 데이터를 읽는 위험영역이라 가정으로 메우지 않는다. `status: blocked`로 끝내고 어긋난 곳을 보고한다.
- 하지 마라: 이미 머지된 마이그레이션 파일을 고치는 것. 이유: `docs/conventions/persistence.md`.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew batchTest
./gradlew concurrencyTest
test -f src/main/resources/db/migration/V23__add_payment_member_order_index.sql
# expect: 1
test -f src/main/java/com/commerce/order/application/port/OrderPaymentReader.java
# expect: 1
test -f src/main/java/com/commerce/payment/infrastructure/persistence/OrderPaymentReaderAdapter.java
# expect: 1
test -f src/main/java/com/commerce/order/application/dto/OrderPaymentResult.java
# expect: 1
test -f src/main/java/com/commerce/order/application/port/dto/OrderPaymentSummary.java
# expect: 1
grep -rq "unpayableByOrderId" src/main
```
