# Step 1 — in-progress-order-query

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

`GET /orders/in-progress`를 더한다. 로그인한 회원의 진행 중인 주문이 있으면 주문 번호·주문 금액·품목·주문 경로와, 결제를 확인 중이면 그 결제 번호를 돌려주고 없으면 `order: null`이다.

## 관련 문서

> 구현 전에 **읽을** 문서. 확인할 대상은 아래 `## 검증 대상`에 적는다.

- `docs/spec-harness/implementations/F07-v7-order-creation/spec.md` — 이번 범위, 플랫폼 요구, Edge Cases, Clarifications
- `docs/spec-harness/implementations/F07-v7-order-creation/verification.md` — 시나리오마다 확인하는 방법, 늦게 반영되는 결과를 기다리는 시간
- `docs/spec-harness/implementations/F07-v7-order-creation/upstream/scenarios.md`·`docs/spec-harness/implementations/F07-v7-order-creation/upstream/contract.md`·`docs/spec-harness/implementations/F07-v7-order-creation/upstream/openapi.yaml` — 가져온 시나리오와 계약(읽기만)
- `docs/spec-harness/implementations/F07-v7-order-creation/architecture.md` — '변경 대상'의 `OrderQueryService`·`OrderController` 줄, '데이터 흐름'의 진행 중인 주문 조회
- `docs/spec-harness/implementations/F07-v7-order-creation/data-model.md` — '용어'의 진행 중인 주문, 'Order'의 `isInProgress`

## 검증 대상

- F07-SCN-038 진행 중인 주문, 확인 중인 결제가 있는 주문, 결제 완료·취소·만료 시점이 지난 주문만 있는 경우의 조회 (F07-FR-016)
- F07-SCN-039 진행 중인 주문으로 결제 시작·승인하면 주문 금액으로 결제 완료이고 재고가 그대로다 (F07-FR-017)
- F07-SCN-047 중 다른 회원에게만 진행 중인 주문이 있으면 `order: null`, 로그인하지 않은 조회는 `UNAUTHORIZED` (F07-FR-015)
- P-SCN-014 중 진행 중인 주문 조회는 계약의 오류 코드로만 답한다 (F07-FR-001 ~ F07-FR-018)
- phase `1-order-create`가 DB로 확인한 것을 진행 중인 주문 조회 응답으로 다시 본다: F07-SCN-005·007·008·010·017·019·030과 P-SCN-009·012의 거부 뒤 조회가 그대로다, F07-SCN-028의 거부 뒤 조회가 앞 주문을 돌려준다 (F07-FR-009, F07-FR-013)
- P-SCN-013 중 진행 중인 주문 조회가 새 주문을 돌려준다 (F07-FR-013, F07-FR-016)

## 구현 지시

1. 검증 대상의 시나리오를 먼저 테스트로 옮긴다. 시나리오와 `docs/spec-harness/implementations/F07-v7-order-creation/verification.md`가 적은 값·경계·확인 방법을 그대로 쓰고, 기존 테스트 구조에 맞춰 둔다. 동시성 시나리오는 실제 DB를 쓰는 동시성 테스트(`./gradlew concurrencyTest`)로 실제 경합을 일으켜 확인한다. 대역으로 바꾼 단위 테스트만으로 통과시키지 않는다(`docs/conventions/testing.md`).
2. 진행 중 자리를 호출자의 회원 번호로 찾아 `PendingPaymentReader`로 확인 중인지 보고, `Order.isInProgress`가 참일 때만 돌려준다. 상품 이름은 `ProductNameReader`로 읽는다. 읽기 트랜잭션이다.
3. 응답 모양은 `docs/spec-harness/implementations/F07-v7-order-creation/upstream/openapi.yaml`의 이 엔드포인트를 따른다.
4. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 이 작업은 주문·결제·재고, 곧 돈과 재고가 오가는 흐름이라 설계(`docs/spec-harness/implementations/F07-v7-order-creation/architecture.md`의 '예외 및 실패 처리', `docs/spec-harness/implementations/F07-v7-order-creation/data-model.md`)에 없는 예외를 찾으면 공통 처리로 두지 말고 `status: blocked`로 끝내 상황을 보고한다.

## 주의사항

- 하지 마라: 결제사 호출을 트랜잭션 안에서 하는 것. 이유: `docs/spec-harness/implementations/F07-v7-order-creation/plan.md` '원칙 점검'의 트랜잭션 경계.
- 하지 마라: `@Transactional` 메서드 안에서 낙관 락 충돌이나 유일 제약 위반을 잡아 다시 시도하는 것. 이유: 첫 충돌로 트랜잭션이 롤백만 할 수 있는 상태가 돼 다시 시도가 모두 실패한다. 다시 판정은 트랜잭션 밖 usecase의 `ContentionRetry`가 한다(`docs/conventions/optimistic-lock.md`).
- 하지 마라: application 계층에서 `jakarta.persistence` 예외를 참조하거나 서비스에서 `EntityManager.flush()`를 직접 부르는 것. 이유: `docs/conventions/exception.md` '예외의 노출 범위'와 `docs/conventions/package-structure.md`. 먼저 DB에 써야 하는 저장은 저장 port의 `saveChecked`로 한다.
- 하지 마라: `docs/spec-harness/implementations/F07-v7-order-creation/upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드·테스트 이름·주석에 `F07-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: spec은 작업 뒤 `_archive`로 옮겨져 ID가 뜻을 잃는다(`CLAUDE.md` 핵심 규칙 4). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 실제 토스 API를 부르거나 `.env*`의 값을 읽어 로그·출력에 내는 것. 이유: 실제 결제사 호출은 사용자에게 먼저 물어야 하고, 비밀 값은 화면·로그에 내지 않는다.
- 하지 마라: spec 문서와 지금 코드가 어긋날 때 한쪽을 골라 메우는 것. 이유: 주문·결제는 위험영역이라 가정으로 메우지 않는다. `status: blocked`로 끝내고 어긋난 곳을 보고한다.
- 하지 마라: 진행 중인지를 서비스나 쿼리 조건으로 따로 판정하는 것. 이유: 진행 중 판정은 `Order.isInProgress` 한 곳이다(`docs/spec-harness/implementations/F07-v7-order-creation/data-model.md`).

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew batchTest
./gradlew concurrencyTest
```
