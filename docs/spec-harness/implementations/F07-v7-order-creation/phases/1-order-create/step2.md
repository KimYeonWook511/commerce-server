# Step 2 — order-create-in-progress-contention

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

회원마다 진행 중인 주문 하나를 진행 중 자리의 유일 제약으로 지킨다. 진행 중이면 `ORDER_IN_PROGRESS`, 자리를 쥔 옛 주문이 진행 중이 아니면 주문 생성이 같은 트랜잭션에서 만료 처리한다. Redis 선점을 지우고, 경합에 진 주문 생성은 트랜잭션 밖에서 처음부터 다시 판정한다. 주문 만료와 승인 직전 쓰기는 주문 행을 비관적 락으로 먼저 잡는다.

## 관련 문서

> 구현 전에 **읽을** 문서. 확인할 대상은 아래 `## 검증 대상`에 적는다.

- `docs/spec-harness/implementations/F07-v7-order-creation/spec.md` — 이번 범위, 플랫폼 요구, Edge Cases, Clarifications
- `docs/spec-harness/implementations/F07-v7-order-creation/verification.md` — 시나리오마다 확인하는 방법, 늦게 반영되는 결과를 기다리는 시간
- `docs/spec-harness/implementations/F07-v7-order-creation/upstream/scenarios.md`·`docs/spec-harness/implementations/F07-v7-order-creation/upstream/contract.md`·`docs/spec-harness/implementations/F07-v7-order-creation/upstream/openapi.yaml` — 가져온 시나리오와 계약(읽기만)
- `docs/spec-harness/implementations/F07-v7-order-creation/data-model.md` — '주문 생성의 판정' 4번, '주문 상태', '불변식'
- `docs/spec-harness/implementations/F07-v7-order-creation/architecture.md` — '변경 대상'의 `CreateOrderUseCase`·`CreateOrderService`·`ExpireOrderService`·`PaymentService.markInProgress`·`DuplicateOrderAttemptException`·`PendingPaymentReader`·`OrderRepository`·지우는 클래스 줄, '설계 방향', '데이터 흐름'의 주문 생성, '예외 및 실패 처리'
- `docs/spec-harness/implementations/F07-v7-order-creation/adr.md` — ADR-L1(진행 중 자리, 비관적 락 순서), ADR-L5(다시 판정과 유일 제약 위반)
- `docs/conventions/optimistic-lock.md` — '저장 port 메서드는 부르는 쪽이 무엇에 기대는지로 가른다', '3.4 retry — skip과 같은 기준'
- `docs/conventions/exception.md` — '유일 제약 위반을 도메인 예외로 바꾸는 경우', '도메인 예외의 타입과 상속'
- `docs/conventions/package-structure.md` — '예외를 어느 레이어에 두나'

## 검증 대상

- F07-SCN-016 같은 키·같은 내용을 동시에 보내면 모두 같은 주문이고 재고는 한 번만 준다 (F07-FR-007)
- F07-SCN-020 만료 시점이 지나면 결제 시작이 `ORDER_NOT_PAYABLE` (F07-FR-010)
- F07-SCN-021 결제하지 않은 주문은 만료 시점 뒤 취소다 (F07-FR-011)
- F07-SCN-022 만료로 취소된 주문의 상품 재고가 한 번만 돌아온다 (F07-FR-012)
- F07-SCN-023 확인 중인 결제가 있으면 만료 시점이 지나도 결제 전이고 재고가 그대로다 (F07-FR-011)
- F07-SCN-024 그 결제가 완료로 확정되면 결제 완료이고 재고가 그대로다 (F07-FR-011)
- F07-SCN-025 그 결제가 실패나 받아들이지 않음으로 확정되면 취소이고 재고가 돌아온다 (F07-FR-011, F07-FR-012)
- F07-SCN-026 받아들이지 않음인 시도만 있는 주문도 취소되고 재고가 돌아온다 (F07-FR-011, F07-FR-012)
- F07-SCN-027 만료 시점 전후의 승인 요청과 주문 만료가 겹치면 둘 가운데 하나다 (F07-FR-011, F07-FR-012)
- F07-SCN-028 진행 중인 주문이 있으면 새 키의 주문 생성이 `ORDER_IN_PROGRESS`이고 앞 주문과 재고가 그대로다 (F07-FR-013, F07-FR-009)
- F07-SCN-031 중 다른 회원의 주문에 묶인 키로 동시에 보내도 자기 주문이 만들어진다 (F07-FR-007, F07-FR-015)
- F07-SCN-034 결제 완료·취소 뒤 새 키로 보내면 새 주문이 만들어진다 (F07-FR-007)
- F07-SCN-036 마지막 재고 주문이 만료로 취소돼 재고가 돌아오면 새 주문이 만들어지고 관리자 상품 상세의 판매 상태가 주문 전과 같다 (F07-FR-003, F07-FR-012)
- F07-SCN-037 한 회원이 다른 키로 동시에 보내면 하나만 만들어지고 나머지는 `ORDER_IN_PROGRESS` (F07-FR-013)
- F07-SCN-048 만료 시점이 지났고 확인 중인 결제가 없는 주문은 취소 전이어도 새 주문을 막지 않는다 (F07-FR-013)
- P-SCN-012 주문 생성이 재고 차감에서 거부되거나 오류로 끝나면 진행 중인 주문이 남지 않는다 (F07-FR-009, F07-FR-013)
- P-SCN-013 만료 시점이 지난 옛 주문이 있는 회원의 새 주문이 만들어지고 옛 주문은 같은 트랜잭션에서 취소된다 (F07-FR-013, F07-FR-016)
- P-SCN-015 만료 시점이 지난 옛 주문의 승인 요청과 새 주문 생성이 겹치면 둘 중 하나이고 진행 중인 주문은 많아야 하나다. 주문 생성이 옛 주문과 결제 시도를 읽은 뒤, 만료 처리가 주문 행을 잠그기 전에 승인 직전 쓰기가 커밋하는 순서를 latch로 만든다 (F07-FR-013, ADR-L1)
- P-SCN-018 중 결제 완료나 주문 만료로 취소되면 새 주문을 만들 수 있다 (F07-FR-013). 포기 뒤는 phase 2가 본다

## 구현 지시

1. 검증 대상의 시나리오를 먼저 테스트로 옮긴다. 시나리오와 `docs/spec-harness/implementations/F07-v7-order-creation/verification.md`가 적은 값·경계·확인 방법을 그대로 쓰고, 기존 테스트 구조에 맞춰 둔다. 동시성 시나리오는 실제 DB를 쓰는 동시성 테스트(`./gradlew concurrencyTest`)로 실제 경합을 일으켜 확인한다. 대역으로 바꾼 단위 테스트만으로 통과시키지 않는다(`docs/conventions/testing.md`).
   진행 중인 주문 조회 API는 phase `2-in-progress-abandon`에서 생긴다. 이 step의 시나리오가 진행 중인 주문 조회로 확인하라는 부분(거부 뒤 그대로인 것, P-SCN-013의 새 주문을 돌려주는 것)은 DB의 진행 중 자리와, 이어서 새 키로 보낸 주문 생성이 `ORDER_IN_PROGRESS`를 받는지로 확인한다. 조회 응답으로 다시 보는 것은 phase 2 step 1이 맡는다.
2. Redis 선점을 지운다: `OrderIdempotencyStore`, `RedisOrderIdempotencyStore`, `OrderIdempotencyStoreUnavailableException`, 그 테스트(`RedisOrderIdempotencyStoreTest`), `CreateOrderUseCase`가 `@Value` 기본값으로 읽는 `order.idempotency.ttl-seconds`와 그 코드. 설정 파일에는 이 키가 없다.
3. `OrderRepository`에 진행 중 자리로 주문을 찾는 메서드와 `saveChecked`를 더한다. persistence adapter는 저장 때 `uk_order_in_progress_member`·`uk_order_member_idempotency` 위반만 `order/domain/exception/`에 두는 `DuplicateOrderAttemptException`(`RuntimeException` 직접 상속)으로 옮기고 그 밖은 그대로 올린다. `saveChecked`는 `saveAndFlush`로 저장하고 행 버전 충돌을 `ORDER_CONCURRENTLY_MODIFIED`로 옮긴다.
4. 확인 중인 결제 시도를 묻는 port `PendingPaymentReader`를 order application에 두고 payment가 구현한다(`PendingPaymentReaderAdapter`).
5. `ExpireOrderService.expireOrder`가 주문 행을 `FOR UPDATE`로 읽은 뒤 결제를 닫고(주문 → 결제 순), 만료했는지를 돌려준다. 만료 배치가 고르는 대상과 만료 결과는 그대로다. 만료가 겹치면 주문 행 잠금으로 하나씩 처리된다. 뒤에 온 쪽은 잠금 뒤 취소를 보고 멈추고, 잠금 전에 그 주문을 읽어 둔 쪽(주문 생성이나 만료 배치의 청크)만 행 버전 충돌로 져 다시 판정한다.
   승인 직전 쓰기(`PaymentService.markInProgress`)도 주문 행을 `findByIdForUpdate`로 먼저 읽은 뒤 결제할 수 있는지 판정한다. 판정 순서는 지금과 같다. 두 흐름이 모두 주문 → 결제 순으로 잡아야 서로 기다리다 데드락에 빠지지 않는다.
   주문 행 잠금 때문에 성립하지 않게 된 기존 동시성 테스트(`ExpireOrderServiceConcurrencyTest`, `ApprovePaymentUseCaseConcurrencyTest` 중 진 쪽을 첫 쓰기에서 세우는 것, `StartPaymentUseCaseConcurrencyTest` 중 만료와 겹치는 것)는 확인하려던 결과가 하나로 정해지는지를 새 잠금에서 다시 확인하게 고친다. 주문 행을 잠그는 두 흐름이 겹치면 먼저 잠근 쪽이 이기고 기다린 쪽은 그 커밋을 보고 판정한다. 테스트를 세우는 자리는 주문 잠금을 쥐기 전으로 옮긴다. 주문 행을 잠그지 않는 결제 시작과 겹치는 테스트는 지금처럼 결제 행 버전에서 걸리는 것을 확인한다.
6. `CreateOrderService`에 '주문 생성의 판정' 4번을 넣는다. 진행 중 자리로 옛 주문을 찾아 `PendingPaymentReader`로 확인 중인지 보고, `isInProgress`면 `ORDER_IN_PROGRESS`, 아니면 `ExpireOrderService.expireOrder`로 만료 처리한 뒤 옛 주문을 `saveChecked`로 저장해 자리 비우기를 새 주문 저장보다 먼저 DB에 쓴다. 이 호출이 충돌 확정뿐 아니라 이 쓰기 순서에도 기댄다는 것을 그 옆에 주석 한 줄로 남긴다. 새 주문이 거부되면 이 만료도 함께 롤백된다.
7. `CreateOrderUseCase`가 트랜잭션 밖에서 `ContentionRetry`로 `CreateOrderService`를 부른다. 다시 판정할 충돌은 `DuplicateOrderAttemptException`, `ORDER_CONCURRENTLY_MODIFIED`, 만료 처리가 결제를 저장할 때 예외를 바꾸지 않아 그대로 올라오는 `OptimisticLockingFailureException` 셋이다. 세 번 다 지면 `INTERNAL_ERROR`다. 데드락과 락 대기 시간 초과는 다시 판정하지 않는다.
   step 1이 주문 하나만 만들어지는지까지 단언하게 고친 `OrderCreateUseCaseConcurrencyTest`의 대소문자만 다른 키 동시 요청 테스트에, 진 쪽이 `ORDER_IN_PROGRESS`를 받는다는 단언을 더한다.
8. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 이 작업은 주문·결제·재고, 곧 돈과 재고가 오가는 흐름이라 설계(`docs/spec-harness/implementations/F07-v7-order-creation/architecture.md`의 '예외 및 실패 처리', `docs/spec-harness/implementations/F07-v7-order-creation/data-model.md`)에 없는 예외를 찾으면 공통 처리로 두지 말고 `status: blocked`로 끝내 상황을 보고한다.

## 주의사항

- 하지 마라: 결제사 호출을 트랜잭션 안에서 하는 것. 이유: `docs/spec-harness/implementations/F07-v7-order-creation/plan.md` '원칙 점검'의 트랜잭션 경계.
- 하지 마라: `@Transactional` 메서드 안에서 낙관 락 충돌이나 유일 제약 위반을 잡아 다시 시도하는 것. 이유: 첫 충돌로 트랜잭션이 롤백만 할 수 있는 상태가 돼 다시 시도가 모두 실패한다. 다시 판정은 트랜잭션 밖 usecase의 `ContentionRetry`가 한다(`docs/conventions/optimistic-lock.md`).
- 하지 마라: application 계층에서 `jakarta.persistence` 예외를 참조하거나 서비스에서 `EntityManager.flush()`를 직접 부르는 것. 이유: `docs/conventions/exception.md` '예외의 노출 범위'와 `docs/conventions/package-structure.md`. 먼저 DB에 써야 하는 저장은 저장 port의 `saveChecked`로 한다.
- 하지 마라: `docs/spec-harness/implementations/F07-v7-order-creation/upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드·테스트 이름·주석에 `F07-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: spec은 작업 뒤 `_archive`로 옮겨져 ID가 뜻을 잃는다(`CLAUDE.md` 핵심 규칙 4). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 실제 토스 API를 부르거나 `.env*`의 값을 읽어 로그·출력에 내는 것. 이유: 실제 결제사 호출은 사용자에게 먼저 물어야 하고, 비밀 값은 화면·로그에 내지 않는다.
- 하지 마라: spec 문서와 지금 코드가 어긋날 때 한쪽을 골라 메우는 것. 이유: 주문·결제는 위험영역이라 가정으로 메우지 않는다. `status: blocked`로 끝내고 어긋난 곳을 보고한다.
- 하지 마라: 회원 행이나, 자기 옛 주문이 아닌 주문 행을 잠그는 것. 이유: 처음 주문하는 회원끼리 기다리지 않게 하려고 유일 제약으로 하나만 이기게 했다(`docs/spec-harness/implementations/F07-v7-order-creation/adr.md` ADR-L1). 재고 행은 설계대로 맨 뒤에서 상품 번호 순으로 잠근다.
- 하지 마라: 만료 처리를 주문 생성 쪽에 따로 사본으로 만드는 것. 이유: 배치와 주문 생성이 같은 `expireOrder`를 쓰기로 했다(`docs/spec-harness/implementations/F07-v7-order-creation/plan.md` '복잡도·예외 기록').
- 하지 마라: 주문 행 잠금으로 깨진 기존 동시성 테스트를 지우거나 끄는 것. 이유: 만료·승인·결제 시작이 겹칠 때 결과가 하나로 정해진다는 확인이 사라진다.
- 하지 마라: 옛 주문의 자리 비우기를 그냥 `save`로 저장하는 것. 이유: 커밋 때까지 DB에 나가지 않아 새 주문 INSERT가 옛 자리와 유일 제약에서 부딪힌다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew batchTest
./gradlew concurrencyTest
# expect: 1
test -f src/main/java/com/commerce/order/application/port/OrderIdempotencyStore.java
# expect: 1
test -f src/main/java/com/commerce/order/infrastructure/cache/RedisOrderIdempotencyStore.java
# expect: 1
test -f src/main/java/com/commerce/order/infrastructure/OrderIdempotencyStoreUnavailableException.java
# expect: 1
grep -rq "ttl-seconds" src/main
```
