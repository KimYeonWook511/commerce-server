# Step 1 — order-payment-refund-amount-64bit

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

주문·결제·환불·주문 내역의 금액 가운데 `int`를 넘을 수 있는 것을 `long`·`BIGINT`로 넓히고, 주문 생성의 넘침 거부(`ORDER_AMOUNT_OVERFLOW`)를 없앤다. 주문 금액이 `int` 상한을 넘는 주문이 만들어지고 결제·취소·환불·주문 내역까지 그 금액 그대로가 된다. 장바구니는 step 2가 한다.

## 관련 문서

> 구현 전에 **읽을** 문서. 확인할 대상은 아래 `## 검증 대상`에 적는다.

- `docs/spec-harness/implementations/F07-v7-order-amount-64bit/spec.md` — 이번 범위, 플랫폼 요구, Clarifications(정한 것과 근거)
- `docs/spec-harness/implementations/F07-v7-order-amount-64bit/verification.md` — 시나리오마다 확인하는 방법, "큰 주문"의 정의, `sandboxTest` 손 실행
- `docs/spec-harness/implementations/F07-v7-order-amount-64bit/upstream/contract.md`·`docs/spec-harness/implementations/F07-v7-order-amount-64bit/upstream/scenarios.md`·`docs/spec-harness/implementations/F07-v7-order-amount-64bit/upstream/openapi.yaml` — 가져온 계약과 시나리오(읽기만). '금액', '입력 제약'
- `docs/spec-harness/implementations/F07-v7-order-amount-64bit/data-model.md` — '금액의 범위'(넓히는 금액·두는 금액·이미 `long`인 금액), '금액을 다루는 규칙'
- `docs/spec-harness/implementations/F07-v7-order-amount-64bit/db-schema.md` — V24 마이그레이션
- `docs/spec-harness/implementations/F07-v7-order-amount-64bit/adr.md` — ADR-L1(금액 넓히기), ADR-L2·L3(결제사 port 승인 인자 `long`)
- `docs/spec-harness/implementations/F07-v7-order-amount-64bit/common-handling-checks.md` — 공통 처리로 둔 예외를 적는 곳
- `docs/conventions/persistence.md`·`docs/conventions/exception.md`·`docs/conventions/testing.md`·`docs/conventions/package-structure.md`

## 검증 대상

- F07-SCN-001 큰 주문이 만들어지고 응답의 주문 금액이 2,970,000,000, 결제 시작 금액도 같다 (F07-FR-001, F07-FR-006)
- F07-SCN-010 큰 주문의 합계와 다른 본 금액, 합계보다 정확히 2^32 큰 본 금액은 `ORDER_AMOUNT_CHANGED`다 (F07-FR-005)
- F07-SCN-012 큰 주문의 합계와 같은 본 금액이면 주문이 만들어진다 (F07-FR-005)
- F07-SCN-013 큰 주문 뒤 가격을 내려도 결제 시작 금액이 2,970,000,000이고, 세 품목을 함께 취소한 환불 금액이 2,970,000,000이다 (F07-FR-006)
- F07-SCN-014 큰 주문에 묶인 주문 멱등 키로 같은 내용을 다시 보내면 같은 주문 금액으로 돌아온다 (F07-FR-007)
- F07-SCN-017 큰 주문에 묶인 주문 멱등 키에 2^32만큼 다른 본 금액이면 `ORDER_IDEMPOTENCY_KEY_CONFLICT`다 (F07-FR-007)
- F07-SCN-038 큰 주문이 진행 중이면 조회의 주문 금액이 2,970,000,000이다 (F07-FR-016)
- P-SCN-001 결제창 금액 2,970,000,000으로 승인을 보내고 승인 금액이 그 값으로 저장된다 (P-FR-001)
- P-SCN-002 주문 금액보다 정확히 2^32 큰 결제창 금액은 결제사를 부르지 않고 `WINDOW_AMOUNT_MISMATCH`로 실패한다 (P-FR-001)
- P-SCN-003 승인·조회 응답의 `totalAmount` 2,970,000,000을 승인으로 읽는다 (P-FR-001)
- P-SCN-004 정확히 2^32 큰 금액으로 승인됐다는 답이면 결제가 `AMOUNT_MISMATCH`로 받아들이지 않음(`REJECTED`)이 되고 승인한 금액 그대로 환불이 열린다 (P-FR-001, P-FR-002)
- P-SCN-005 세 품목 취소가 결제사에 2,970,000,000을 보내고 누적 환불액·돌려준 금액·취소 응답이 맞다 (P-FR-002)
- P-SCN-006 2,500,000,000 환불 뒤 남은 금액을 넘는 환불은 지금처럼 `REFUND_LIMIT_EXCEEDED`로 열리지 않고 470,000,000은 열린다 (P-FR-002)
- P-SCN-007 운영자 환불 목록에 큰 주문의 환불 금액이 그대로 보이고, 운영자 환불이 취소 금액과 잔액 확인 값으로 2,970,000,000을 보낸다 (P-FR-002)
- P-SCN-008 주문 내역 목록·상세의 주문 금액과 환불 요약 금액이 2,970,000,000이다 (P-FR-003)
- P-SCN-010 `int` 상한을 넘는 금액이 Flyway 스키마의 주문·결제·환불 컬럼에 저장되고 그대로 읽힌다 (P-FR-001, P-FR-002, F07-SCN-001)
- P-SCN-011 환불 재확인에서 잔액 2,970,000,000이면 새 키로 다시 보내고 2,969,999,999면 `REFUNDABLE_AMOUNT_EXCEEDED`다 (P-FR-002)
- P-SCN-012 2,200만 원 상품 99개의 주문 금액·결제 시작 금액·환불 금액이 2,178,000,000이다 (F07-FR-001, F07-FR-006, P-FR-002)
- 기존 동작 유지: F07-SCN-015·016·018·031·052와 기존 주문·결제·취소·환불·대사 테스트가 그대로 통과한다. 잠금·버전을 바꾸지 않아 주문·결제·환불 동시 요청의 결과가 지금과 같고, 기존 `concurrencyTest`가 확인한다

## 구현 지시

1. 검증 대상의 시나리오를 먼저 테스트로 옮긴다. 시나리오와 `verification.md`가 적은 값·경계(2,970,000,000, 2^32 차이, 2,178,000,000, 2,969,999,999)와 확인 방법(단위·API 통합·`FakeTossServer`·Flyway 스키마 통합)을 그대로 쓰고, 기존 테스트 구조에 맞춰 둔다.
2. Flyway `V24__widen_order_payment_refund_amounts.sql`로 `db-schema.md`의 컬럼을 넓힌다. NULL 허용과 기본값은 지금 정의를 그대로 옮긴다. 엔티티 타입 변경과 같은 커밋에 넣는다.
3. `data-model.md` '넓히는 금액'의 필드·인자·반환값·응답을 지금 `int`면 `long`, 지금 `Integer`면 `Long`으로 넓히고 null의 뜻은 그대로 둔다. 결제사 port의 승인은 `approve(Payment, long, PgCallSource)`가 된다. 상품 가격과 주문 품목 단가는 `int`로 둔다.
4. 단가 × 수량은 `long`으로 곱하고, 품목 금액을 더하는 자리는 `long`으로 더한다. 주문 품목을 더하는 자리와 `OrderItem`의 취소 금액 계산이 대상이다. `Order.create`가 본 금액과 비교하는 합계가 곧 저장되는 주문 금액이 되게 한다. 따로 계산한 두 값을 두지 않는다.
5. 토스 응답의 `totalAmount`는 64비트 정수로 읽는다. 64비트 정수가 아니면 지금처럼 금액을 모르는 것으로 본다.
6. `Order.create`의 넘침 거부와 `OrderErrorCode.ORDER_AMOUNT_OVERFLOW`를 지운다. 합계는 본 금액과만 비교한다. 이 코드를 쓰던 테스트는 큰 주문이 만들어지는 쪽으로 고친다.
7. 승인 요청의 결제창 금액(`ApprovePaymentRequest.amount`)을 64비트로 받는다. 지금의 값 검사(`@Positive` 등)는 그대로 둔다.
8. 토스 어댑터를 고친 뒤 사람이 `./gradlew sandboxTest`를 손으로 돌린다. 이 step의 AC에는 넣지 않는다. 실제 결제사 키가 필요하다.
9. spec에 없는 예외를 만나거나 멈출 때(`status: blocked`)는 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 공통 처리로 두었으면 `docs/spec-harness/implementations/F07-v7-order-amount-64bit/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 두 `Long`을 `==`·`!=`로 비교하는 것. 이유: 값이 아니라 객체를 비교해 큰 금액이 늘 다르다고 나온다. 한쪽을 `long`으로 두거나 `equals`로 비교한다(`data-model.md` '금액을 다루는 규칙').
- 하지 마라: 금액에 `int` 곱셈·덧셈을 남기거나 `long`을 `(int)`로 줄이는 것. 이유: 2^32만큼 다른 값이 같은 값으로 보여 돈이 잘못 확정된다.
- 하지 마라: 상품 가격·주문 품목 단가(`tbl_product.price`, `tbl_order_item.unit_price`)를 넓히거나 상품 가격 상한 검사를 더하는 것. 이유: 이번 범위 밖이다(상한은 이슈 #480).
- 하지 마라: 트랜잭션 경계, 결제사 호출 위치, 재시도·제한 시간을 바꾸는 것. 이유: 이번 작업은 금액 타입만 바꾼다(`plan.md` '트랜잭션 경계 점검').
- 하지 마라: 실제 토스 API를 부르거나 `.env*`의 값을 읽어 로그·출력에 내는 것. 이유: 실제 결제사 호출은 사람이 한다. 비밀 값은 내지 않는다.
- 하지 마라: 이미 머지된 마이그레이션 파일을 고치는 것. 이유: `docs/conventions/persistence.md`.
- 하지 마라: `docs/spec-harness/implementations/F07-v7-order-amount-64bit/upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드·테스트 이름·주석에 `F07-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: 코드 주석·테스트명에 spec 내부 ID를 남기지 않는다(`CLAUDE.md` '핵심 규칙'). 근거가 필요하면 문장으로 적는다.
- 하지 마라: spec 문서와 지금 코드가 어긋날 때 한쪽을 골라 메우는 것. 이유: 결제·데이터 모델 위험영역이라 가정으로 메우지 않는다. `status: blocked`로 끝내고 어긋난 곳을 보고한다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew batchTest
./gradlew concurrencyTest
test -f src/main/resources/db/migration/V24__widen_order_payment_refund_amounts.sql
# expect: 1
grep -rq "ORDER_AMOUNT_OVERFLOW" src
```
