# Step 1 — cart-removal-on-payment-complete

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

장바구니 주문(`CART`)의 결제가 완료되면, 결제 완료를 확정하는 트랜잭션 안에서 구매자의 주문 품목 상품 장바구니 항목을 비관적 락으로 잠가 주문 수량만큼 뺀다. 회원의 장바구니 삭제도 낙관 락 충돌을 다시 시도한다.

## 관련 문서

> 구현 전에 **읽을** 문서. 확인할 대상은 아래 `## 검증 대상`에 적는다.

- `docs/spec-harness/implementations/F07-v7-order-creation/spec.md` — 이번 범위, 플랫폼 요구, Edge Cases, Clarifications
- `docs/spec-harness/implementations/F07-v7-order-creation/verification.md` — 시나리오마다 확인하는 방법, 늦게 반영되는 결과를 기다리는 시간
- `docs/spec-harness/implementations/F07-v7-order-creation/upstream/scenarios.md`·`docs/spec-harness/implementations/F07-v7-order-creation/upstream/contract.md`·`docs/spec-harness/implementations/F07-v7-order-creation/upstream/openapi.yaml` — 가져온 시나리오와 계약(읽기만)
- `docs/spec-harness/implementations/F07-v7-order-creation/architecture.md` — '변경 대상'의 `PaymentApprovalService.confirm`·`CartItemSubtractor`·`CartItemSubtractorAdapter`·`RemoveCartItemUseCase` 줄, '데이터 흐름'의 장바구니 빼기, '예외 및 실패 처리'
- `docs/spec-harness/implementations/F07-v7-order-creation/data-model.md` — '관계', 'CartItem', '장바구니 항목', 'Order'의 `removesFromCartOnPayment`
- `docs/spec-harness/implementations/F07-v7-order-creation/adr.md` — ADR-L3
- `src/main/java/com/commerce/common/retry/ContentionRetry.java` — 경합에 진 요청을 처음부터 다시 하는 공용 재시도
- `docs/conventions/package-structure.md` — '충돌 반응(skip·retry)을 두는 자리'
- `docs/conventions/optimistic-lock.md` — '3.4 retry — skip과 같은 기준'

## 검증 대상

- F07-SCN-049 `CART` 주문의 결제 완료 뒤 장바구니에서 주문한 상품만 빠진다 (F07-FR-001, F07-FR-019)
- F07-SCN-050 `DIRECT` 주문의 결제 완료 뒤 장바구니가 그대로다 (F07-FR-001, F07-FR-019)
- F07-SCN-051 다시 채운 주문서의 주문도 주문 경로로만 갈린다 (F07-FR-019)
- P-SCN-001 N개 담긴 상품을 M개 주문해 결제 완료되면 N-M개가 되고 M이 N 이상이면 없다. 다른 회원의 장바구니는 그대로다 (P-FR-001)
- P-SCN-002 더 담기·수량 바꾸기·삭제와 빠지는 것이 겹쳐도 차례로 처리한 것과 같고 서버 오류가 없다 (P-FR-001)
- P-SCN-003 빠지는 때 장바구니에 없는 상품이면 장바구니가 그대로이고 결제는 완료다 (P-FR-001)
- P-SCN-004 같은 시도의 완료가 여러 경로로 드러나도 한 번만 빠진다. 장바구니 주문의 같은 시도 완료가 승인 응답 반영과 대사로 동시에 드러나는 경우도 동시성 테스트로 본다 (P-FR-001)
- P-SCN-005 실패·받아들이지 않음·중단·확인 중, 주문 만료와 포기로는 장바구니가 그대로이고 취소해도 다시 담기지 않는다 (P-FR-002)
- P-SCN-007 같은 상품의 두 장바구니 주문이 잇달아 결제 완료돼도 두 수량의 합만큼 빠진다 (P-FR-001)
- P-SCN-008 바로 주문한 상품은 결제 완료 뒤 장바구니가 수량까지 그대로다 (P-FR-002)
- P-SCN-017 장바구니 빼기의 DB 오류로 결제 완료 확정이 커밋되지 않으면 시도는 확인 중이고, 대사가 완료로 확정하면서 한 번 빠진다 (P-FR-001, ADR-L3)

## 구현 지시

1. 검증 대상의 시나리오를 먼저 테스트로 옮긴다. 시나리오와 `docs/spec-harness/implementations/F07-v7-order-creation/verification.md`가 적은 값·경계·확인 방법을 그대로 쓰고, 기존 테스트 구조에 맞춰 둔다. 동시성 시나리오는 실제 DB를 쓰는 동시성 테스트(`./gradlew concurrencyTest`)로 실제 경합을 일으켜 확인한다. 대역으로 바꾼 단위 테스트만으로 통과시키지 않는다(`docs/conventions/testing.md`).
2. `CartItem.subtractOrdered`가 주문 수량을 빼고 비워지는지를 돌려준다. 수량이 1보다 작아지는 순간이 없다. `Order.removesFromCartOnPayment`는 주문 경로가 `CART`인지 답한다.
3. payment application에 port `CartItemSubtractor`(회원 번호와 상품별 주문 수량을 받음)를 두고, cart infrastructure의 `CartItemSubtractorAdapter`가 구현한다. adapter는 그 회원의 그 상품 장바구니 항목만 상품 번호 순으로 `SELECT ... FOR UPDATE`로 잠가, 비워지면 지우고 아니면 줄이며, 항목이 없으면 건너뛴다. 재고는 건드리지 않는다.
4. `PaymentApprovalService.confirm`이 `COMPLETE`이고 주문이 장바구니에서 뺄 주문이면 같은 트랜잭션에서 `CartItemSubtractor`를 부른다. 대상 회원과 수량은 호출자가 아니라 결제 시도의 주문에서 얻는다. 이 port를 부르는 곳은 이 한 곳이다.
   `CartItemSubtractor`는 그 자체로 멱등하지 않다. 한 번만 빠지는 것은 결제 시도가 `COMPLETE`로 바뀌는 일이 시도마다 한 번뿐이라서 지켜진다. 그래서 P-SCN-004의 "빼는 처리를 다시 불러도 같다"는 같은 시도에 결제 완료 확정(`PaymentApprovalService.complete`·`completeOtherAndFail`, 곧 승인 응답 반영·결제 상태 조회·대사)을 다시 부르는 것으로 확인한다.
5. `RemoveCartItemUseCase`를 더해 장바구니 삭제가 낙관 락에 지면 `ContentionRetry`로 처음부터 다시 한다. 진 것으로 보는 예외는 `OptimisticLockingFailureException`이고, 다 지면 마지막 예외를 그대로 던져 지금과 같은 응답이 나가게 한다. 다시 시도했을 때 항목이 이미 없으면 지금 삭제 동작의 응답을 그대로 둔다. 담기·수량 바꾸기 usecase의 재시도는 이 작업에서 바꾸지 않는다.
6. P-SCN-017은 장바구니 빼기에서 DB 오류를 일으키는 테스트 구성으로 확인한다. 운영 코드에 시험용 분기를 두지 않는다.
7. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 이 작업은 주문·결제·재고, 곧 돈과 재고가 오가는 흐름이라 설계(`docs/spec-harness/implementations/F07-v7-order-creation/architecture.md`의 '예외 및 실패 처리', `docs/spec-harness/implementations/F07-v7-order-creation/data-model.md`)에 없는 예외를 찾으면 공통 처리로 두지 말고 `status: blocked`로 끝내 상황을 보고한다.

## 주의사항

- 하지 마라: 결제사 호출을 트랜잭션 안에서 하는 것. 이유: `docs/spec-harness/implementations/F07-v7-order-creation/plan.md` '원칙 점검'의 트랜잭션 경계.
- 하지 마라: `@Transactional` 메서드 안에서 낙관 락 충돌이나 유일 제약 위반을 잡아 다시 시도하는 것. 이유: 첫 충돌로 트랜잭션이 롤백만 할 수 있는 상태가 돼 다시 시도가 모두 실패한다. 다시 판정은 트랜잭션 밖 usecase의 `ContentionRetry`가 한다(`docs/conventions/optimistic-lock.md`).
- 하지 마라: application 계층에서 `jakarta.persistence` 예외를 참조하거나 서비스에서 `EntityManager.flush()`를 직접 부르는 것. 이유: `docs/conventions/exception.md` '예외의 노출 범위'와 `docs/conventions/package-structure.md`. 먼저 DB에 써야 하는 저장은 저장 port의 `saveChecked`로 한다.
- 하지 마라: `docs/spec-harness/implementations/F07-v7-order-creation/upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드·테스트 이름·주석에 `F07-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: spec은 작업 뒤 `_archive`로 옮겨져 ID가 뜻을 잃는다(`CLAUDE.md` 핵심 규칙 4). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 실제 토스 API를 부르거나 `.env*`의 값을 읽어 로그·출력에 내는 것. 이유: 실제 결제사 호출은 사용자에게 먼저 물어야 하고, 비밀 값은 화면·로그에 내지 않는다.
- 하지 마라: spec 문서와 지금 코드가 어긋날 때 한쪽을 골라 메우는 것. 이유: 주문·결제는 위험영역이라 가정으로 메우지 않는다. `status: blocked`로 끝내고 어긋난 곳을 보고한다.
- 하지 마라: 장바구니 빼기를 outbox나 결제 완료 뒤의 별도 트랜잭션으로 미루는 것. 이유: 결제 완료가 보일 때 이미 빠져 있어야 한다(`docs/spec-harness/implementations/F07-v7-order-creation/adr.md` ADR-L3, `docs/spec-harness/implementations/F07-v7-order-creation/verification.md` 기다리는 시간 표).
- 하지 마라: 장바구니 빼기 실패를 잡아 결제 완료만 커밋하는 것. 이유: 함께 롤백돼 시도가 확인 중으로 남고, 결제사의 결제는 완료된 상태라 대사가 완료로 확정한다(`docs/spec-harness/implementations/F07-v7-order-creation/spec.md` Clarifications).
- 하지 마라: 처리한 결제 시도를 기록하는 테이블·컬럼을 더하거나, `CartItemSubtractor`를 같은 입력으로 두 번 불러 한 번만 빠지기를 기대하는 테스트를 쓰는 것. 이유: 한 번만 빠지는 것은 `COMPLETE` 전이가 시도마다 한 번이라서 지켜지고, `docs/spec-harness/implementations/F07-v7-order-creation/db-schema.md`에 그런 장치가 없다.
- 하지 마라: 장바구니 삭제 재시도를 usecase 안에 반복문으로 따로 만드는 것. 이유: 재시도는 공용 헬퍼에 두고 시도 사이에 짧게 기다린다(`docs/conventions/package-structure.md`, `docs/conventions/optimistic-lock.md`).
- 하지 마라: 없는 항목 삭제의 응답을 바꾸는 것. 이유: 이 구현 spec은 장바구니 삭제 API를 바꾸지 않는다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew batchTest
./gradlew concurrencyTest
```
