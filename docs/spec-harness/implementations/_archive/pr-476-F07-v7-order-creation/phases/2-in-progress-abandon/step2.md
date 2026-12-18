# Step 2 — abandon-order

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

`POST /orders/{orderId}/abandon`(기존 주문 포기)을 더한다. 주문 행을 비관적 락으로 잠근 뒤 판정하고, 결제 대기 시도를 `ORDER_ABANDONED`로 닫고 주문을 취소한 뒤 같은 트랜잭션에서 재고를 늘린다. 주문 행을 먼저 잡는 승인 직전 쓰기와 겹치면 하나씩 처리돼, 포기된 주문에는 결제사를 부르지 않는다.

## 관련 문서

> 구현 전에 **읽을** 문서. 확인할 대상은 아래 `## 검증 대상`에 적는다.

- `docs/spec-harness/implementations/F07-v7-order-creation/spec.md` — 이번 범위, 플랫폼 요구, Edge Cases, Clarifications
- `docs/spec-harness/implementations/F07-v7-order-creation/verification.md` — 시나리오마다 확인하는 방법, 늦게 반영되는 결과를 기다리는 시간
- `docs/spec-harness/implementations/F07-v7-order-creation/upstream/scenarios.md`·`docs/spec-harness/implementations/F07-v7-order-creation/upstream/contract.md`·`docs/spec-harness/implementations/F07-v7-order-creation/upstream/openapi.yaml` — 가져온 시나리오와 계약(읽기만)
- `docs/spec-harness/implementations/F07-v7-order-creation/architecture.md` — '변경 대상'의 `AbandonOrderUseCase`·`AbandonOrderService`·`PaymentCloseCode`·`PaymentService.markInProgress` 줄, '설계 방향', '데이터 흐름'의 기존 주문 포기, '예외 및 실패 처리'
- `docs/spec-harness/implementations/F07-v7-order-creation/data-model.md` — 'Order'의 `decideAbandon`, '주문 상태', '결제 시도'
- `docs/spec-harness/implementations/F07-v7-order-creation/adr.md` — ADR-L2(포기), ADR-L5(다시 판정)
- `docs/conventions/optimistic-lock.md` — '3.4 retry — skip과 같은 기준', '저장 port 메서드는 부르는 쪽이 무엇에 기대는지로 가른다'

## 검증 대상

- F07-SCN-019 중 포기 경로의 주문 번호가 양의 정수가 아니면 `INVALID_REQUEST` (F07-FR-008, F07-FR-009)
- F07-SCN-040 포기 응답 직후 재고가 돌아와 있고 마지막 재고였어도 새 주문이 만들어진다 (F07-FR-018)
- F07-SCN-041 결제 대기 시도를 만든 뒤 포기하고 승인을 요청하면 `ORDER_NOT_PAYABLE`이고 결제사 승인 호출이 없다 (F07-FR-018)
- F07-SCN-042 이미 취소인 주문에 다시·동시에 포기해도 모두 취소이고 재고는 한 번만 돌아온다 (F07-FR-018)
- F07-SCN-043 확인 중인 주문은 만료 시점이 지났어도 `PAYMENT_RESULT_PENDING`, 결제 완료 주문은 `ORDER_ALREADY_PAID` (F07-FR-018)
- F07-SCN-045 포기와 승인 요청이 겹치면 둘 가운데 하나다 (F07-FR-018)
- F07-SCN-046 포기와 주문 만료가 겹쳐도 취소이고 재고는 한 번만 돌아온다 (F07-FR-012, F07-FR-018)
- F07-SCN-047 중 남의 진행 중·결제 완료·취소 주문 포기는 `ORDER_NOT_FOUND`, 로그인하지 않은 포기는 `UNAUTHORIZED` (F07-FR-015)
- P-SCN-006 결제 대기 시도가 있는 주문을 포기하면 그 시도가 결제 상태 조회에서 중단이다 (F07-FR-018)
- P-SCN-014 중 기존 주문 포기는 계약의 오류 코드로만 답한다 (F07-FR-001 ~ F07-FR-018)
- P-SCN-016 포기와 같은 주문의 결제 시작이 겹쳐도 취소이고 재고는 한 번 돌아오며, 남은 시도의 승인 요청은 `ORDER_NOT_PAYABLE`이고 결제사 승인 호출이 없다. 결제 시작이 포기의 결제 조회 뒤에 커밋되고 그 승인 요청이 포기 커밋 전에 오는 순서도 latch로 만든다 (F07-FR-018, ADR-L2)
- P-SCN-018 중 포기로 취소되면 새 주문을 만들 수 있다 (F07-FR-013)
- 옛 주문을 만료 처리하며 주문하는 회원과, 진행 중 자리 인덱스에서 이웃한 회원의 같은 상품 주문 포기가 겹쳐도 데드락 없이 둘 다 끝난다. 동시성 테스트 (F07-FR-013, F07-FR-018, `architecture.md` '테스트 포인트')
- P-SCN-019 중 양의 정수가 아닌 주문 번호의 포기는 `INVALID_REQUEST` (F07-FR-018)

## 구현 지시

1. 검증 대상의 시나리오를 먼저 테스트로 옮긴다. 시나리오와 `docs/spec-harness/implementations/F07-v7-order-creation/verification.md`가 적은 값·경계·확인 방법을 그대로 쓰고, 기존 테스트 구조에 맞춰 둔다. 동시성 시나리오는 실제 DB를 쓰는 동시성 테스트(`./gradlew concurrencyTest`)로 실제 경합을 일으켜 확인한다. 대역으로 바꾼 단위 테스트만으로 통과시키지 않는다(`docs/conventions/testing.md`).
2. `PaymentCloseCode`에 `ORDER_ABANDONED`를 더한다.
3. `Order.decideAbandon`이 포기 판정을 한다. 취소면 그대로 돌려주고, 결제 완료면 `ORDER_ALREADY_PAID`, 확인 중인 결제 시도가 있으면 `PAYMENT_RESULT_PENDING`이다.
4. `AbandonOrderService`(트랜잭션)는 `docs/spec-harness/implementations/F07-v7-order-creation/architecture.md` '데이터 흐름'의 기존 주문 포기 순서를 따른다. 트랜잭션의 첫 읽기가 주문 행 `FOR UPDATE`여야 한다. 없거나 남의 주문이면 `ORDER_NOT_FOUND`이고 상태 판정보다 앞이다. 결제 대기 시도는 `tryExpire(ORDER_ABANDONED)` 뒤 결제 `saveChecked`로, 취소한 주문은 주문 `saveChecked`로 저장해 자리 비우기를 재고 잠금보다 먼저 DB에 쓴 뒤, 상품 번호 순으로 재고를 늘린다. 주문 `saveChecked`가 충돌 확정뿐 아니라 이 쓰기 순서에도 기댄다는 것을 그 옆에 주석 한 줄로 남긴다. 결제는 port 없이 직접 다룬다.
5. `AbandonOrderUseCase`가 트랜잭션 밖에서 `ContentionRetry`로 부른다. 다시 판정할 충돌은 `PAYMENT_CONCURRENTLY_MODIFIED`와 `ORDER_CONCURRENTLY_MODIFIED`이고, 세 번 다 지면 `INTERNAL_ERROR`다.
6. 승인 직전 쓰기는 phase `1-order-create`가 이미 주문 행을 `FOR UPDATE`로 먼저 읽게 바꿨다. 포기도 같은 주문 → 결제 순으로 잡는다.
7. `OrderController`가 포기 경로의 주문 번호를 검사해 양의 정수가 아니면 `INVALID_REQUEST`로 답한다.
8. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 이 작업은 주문·결제·재고, 곧 돈과 재고가 오가는 흐름이라 설계(`docs/spec-harness/implementations/F07-v7-order-creation/architecture.md`의 '예외 및 실패 처리', `docs/spec-harness/implementations/F07-v7-order-creation/data-model.md`)에 없는 예외를 찾으면 공통 처리로 두지 말고 `status: blocked`로 끝내 상황을 보고한다.

## 주의사항

- 하지 마라: 결제사 호출을 트랜잭션 안에서 하는 것. 이유: `docs/spec-harness/implementations/F07-v7-order-creation/plan.md` '원칙 점검'의 트랜잭션 경계.
- 하지 마라: `@Transactional` 메서드 안에서 낙관 락 충돌이나 유일 제약 위반을 잡아 다시 시도하는 것. 이유: 첫 충돌로 트랜잭션이 롤백만 할 수 있는 상태가 돼 다시 시도가 모두 실패한다. 다시 판정은 트랜잭션 밖 usecase의 `ContentionRetry`가 한다(`docs/conventions/optimistic-lock.md`).
- 하지 마라: application 계층에서 `jakarta.persistence` 예외를 참조하거나 서비스에서 `EntityManager.flush()`를 직접 부르는 것. 이유: `docs/conventions/exception.md` '예외의 노출 범위'와 `docs/conventions/package-structure.md`. 먼저 DB에 써야 하는 저장은 저장 port의 `saveChecked`로 한다.
- 하지 마라: `docs/spec-harness/implementations/F07-v7-order-creation/upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드·테스트 이름·주석에 `F07-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: spec은 작업 뒤 `_archive`로 옮겨져 ID가 뜻을 잃는다(`CLAUDE.md` 핵심 규칙 4). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 실제 토스 API를 부르거나 `.env*`의 값을 읽어 로그·출력에 내는 것. 이유: 실제 결제사 호출은 사용자에게 먼저 물어야 하고, 비밀 값은 화면·로그에 내지 않는다.
- 하지 마라: spec 문서와 지금 코드가 어긋날 때 한쪽을 골라 메우는 것. 이유: 주문·결제는 위험영역이라 가정으로 메우지 않는다. `status: blocked`로 끝내고 어긋난 곳을 보고한다.
- 하지 마라: 포기의 재고 복구를 outbox로 넘기는 것. 이유: 계약은 포기로 취소로 보일 때 재고가 이미 돌아와 있다고 정한다(`docs/spec-harness/implementations/F07-v7-order-creation/adr.md` ADR-L2).
- 하지 마라: 남의 주문과 없는 주문의 응답을 다르게 하는 것. 이유: 남의 주문의 존재와 상태가 새어 나간다.
- 하지 마라: 주문 행을 잠그기 전에 결제 시도나 주문을 일반 읽기로 읽는 것. 이유: 첫 일반 읽기가 스냅샷을 정해, 승인 직전 쓰기가 먼저 커밋한 확인 중을 보지 못한다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew batchTest
./gradlew concurrencyTest
```
