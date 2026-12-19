# Step 3 — in-progress-order-clock

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

진행 중인 주문 조회가 결제 시작과 같은 `Clock` 빈에서 지금 시각을 읽어 결제 기한을 판단하게 한다(issue #443).

## 관련 문서

> 구현 전에 **읽을** 문서. 확인할 대상은 아래 `## 검증 대상`에 적는다.

- `docs/spec-harness/implementations/F08-v5-order-history/spec.md` — P-FR-001, Clarifications의 issue #443
- `docs/spec-harness/implementations/F08-v5-order-history/verification.md` — P-SCN-001
- `docs/spec-harness/implementations/F08-v5-order-history/data-model.md` — '용어'의 지금 시각·만료 시점·진행 중인 주문
- `docs/spec-harness/implementations/F08-v5-order-history/architecture.md` — `OrderQueryService` 줄
- `src/main/java/com/commerce/common/time/ClockConfig.java`, `src/main/java/com/commerce/payment/application/usecase/StartPaymentUseCase.java` — 결제 시작이 시각을 읽는 법
- `src/test/java/com/commerce/order/presentation/http/OrderCancelRecoveryApiIntegrationTest.java` — 테스트에서 `Clock`을 바꿔 끼우는 예
- `docs/spec-harness/implementations/F08-v5-order-history/common-handling-checks.md` — 공통 처리로 둔 예외를 적는 곳

## 검증 대상

- P-SCN-001 테스트 시계만 결제 기한 뒤로 옮기면, 확인 중인 시도가 없는 결제 전 주문이면, 결제 시작이 그 주문을 결제할 수 없는 주문으로 거절하고 진행 중인 주문 조회도 없다고 답한다 (P-FR-001)
- 진행 중인 주문 조회의 기존 동작 유지. 기존 진행 중인 주문 조회 테스트가 그대로 통과한다

## 구현 지시

1. P-SCN-001을 먼저 API 통합 테스트로 옮긴다. 운영체제 시계는 그대로 두고 테스트 `Clock`만 결제 기한(60분) 뒤로 옮긴 상태에서, 같은 주문에 결제 시작과 진행 중인 주문 조회를 보낸다.
2. `OrderQueryService.getInProgressOrder`가 지금 시각을 `LocalDateTime.now(clock)`으로 읽어 `Order.isInProgress`에 넘기게 한다. `Clock`은 `ClockConfig`의 빈을 주입받는다. 이 메서드도 `@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)`다.
3. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 멈출 때(`status: blocked`)도 그 절을 따른다. 공통 처리로 두었으면 `docs/spec-harness/implementations/F08-v5-order-history/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 만료 판단이 아닌 다른 시각 읽기(`LocalDateTime.now()`)를 이 step에서 바꾸는 것. 이유: issue #443의 범위는 만료 판단뿐이다(`spec.md` Clarifications).
- 하지 마라: 판정 로직을 서비스에 다시 쓰는 것. 이유: 진행 중인지는 `Order.isInProgress`가 답한다(`data-model.md` 'Order').
- 하지 마라: 코드·테스트 이름·주석에 spec ID나 issue 번호를 남기는 것. 이유: `CLAUDE.md` 핵심 규칙 4. 근거가 필요하면 문장으로 적는다.
- 하지 마라: `docs/spec-harness/implementations/F08-v5-order-history/upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
# expect: 1
grep -q "LocalDateTime.now()" src/main/java/com/commerce/order/application/service/OrderQueryService.java
```
