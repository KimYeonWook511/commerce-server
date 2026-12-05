# Step 2 — recheck-expiry-on-in-progress

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

승인 요청이 결제 대기를 떠나는 두 쓰기(결제창 금액이 달라 실패로 끝내기, 확인 중으로 바꾸기)에서 시도가 아직 결제 대기인지 먼저 보고, 결제 대기면 주문을 다시 봐 그 시각에 결제할 수 없는 주문이면 결제사를 부르지 않고 `ORDER_NOT_PAYABLE`로 거부한다.

## 관련 문서

- `docs/spec-harness/implementations/F01-v4-payment-sync/plan.md` — '구조 결정'
- `docs/spec-harness/implementations/F01-v4-payment-sync/adr.md` — ADR-L1
- `docs/spec-harness/implementations/F01-v4-payment-sync/verification.md` — '플랫폼 시나리오'의 P-SCN-023·024
- `docs/spec-harness/implementations/F01-v4-payment-sync/upstream/contract.md` — '판정 순서'의 승인 요청 표
- `docs/spec-harness/implementations/F01-v4-payment-sync/spec.md` — Clarifications의 만료 시점 질문

## 검증 대상

- P-SCN-023 만료 시점 전에 판정을 통과한 승인 요청이 결제 대기를 실패로 끝내거나 확인 중으로 바꾸려는 때 만료 시점이 지났으면 결제사를 부르지 않고 `ORDER_NOT_PAYABLE`이고, 시도는 결제 대기 그대로이며 결제 상태 조회에 중단으로 보인다. 만료 시점 1ms 전이면 실패로 끝나거나 확인 중으로 바뀐다 (F01-FR-011, F01-FR-016, F01-SCN-032)
- P-SCN-024 같은 결제 번호의 승인 요청 둘 중 하나가 먼저 확인 중으로 바꾼 뒤 만료 시점이 지나 다른 하나가 쓰기에 닿으면, 늦은 요청은 지금 상태(확인 중)를 받고 결제사 승인 요청은 한 번이다 (F01-FR-004, F01-FR-011, F01-SC-003)

## 구현 지시

1. 먼저 P-SCN-023·024를 테스트로 쓴다. 구현 전에는 지금 코드와 답이 다른 확인(만료 시점과 같은 시각의 거부, 판정과 쓰기의 시각을 나눈 승인 요청의 거부)이 실패하는지 본다. 1ms 전·전이 거부·동시성 확인은 새 시각 인자만 더해 컴파일되게 한 지금 동작에서 통과하는 것이 정상이고, 동시성 항목 끝의 순서 뒤집기로 확인한다.
   - 통합: `PaymentService.failBeforeCall`(금액이 다름)과 `PaymentService.markInProgress`에 만료 시점과 같은 시각을 주면 `ORDER_NOT_PAYABLE`이고 시도는 결제 대기 그대로다. 만료 시점 1ms 전을 주면 각각 실패·확인 중이 된다.
   - 통합: `PaymentService.failBeforeCall`(금액이 같을 때와 다를 때)과 `PaymentService.markInProgress`에 이미 확인 중인 시도와 만료 시점 뒤 시각을 주면 `ORDER_NOT_PAYABLE`이 아니라 `PAYMENT_STATUS_TRANSITION_NOT_ALLOWED`다. 두 쓰기의 검사 순서를 이 확인이 잡는다.
   - 통합: 시계가 판정에는 만료 전 시각을, 각 쓰기에 넘길 시각에는 만료 시점 뒤를 돌려주면, 승인 요청(`ApprovePaymentUseCase.approve`)의 응답이 `ORDER_NOT_PAYABLE`이고 결제사 승인 호출이 0번이며, 그 뒤 결제 상태 조회가 중단을 돌려준다. 시계를 옮기는 방법은 `ApprovePaymentUseCaseIntegrationTest`가 쓰는 시계 대역을 따른다.
   - 동시성(`ApprovePaymentUseCaseConcurrencyTest`): 늦은 요청이 확인 중으로 바꾸는 쓰기에 넘길 시각을 읽기 전(예: `pgCallGuard.tryAcquire`)에 멈추고, 먼저 요청이 확인 중으로 커밋한 뒤 풀어 준다. 풀어 준 뒤 늦은 요청이 읽는 시각은 만료 시점 뒤여야 한다. 기존 `pauseLoserBefore(Point.MARK_IN_PROGRESS)`는 시각을 읽은 뒤에 멈춰 이 경합을 재현하지 못하므로 쓰지 않는다. 늦은 요청의 응답이 확인 중이고 결제사 승인 호출이 한 번이다. 구현 뒤 두 쓰기를 각각 만료를 결제 대기보다 먼저 보도록 잠시 바꿔 위 전이 거부 확인과 이 테스트가 실패하는지 보고, 되돌린다. 그 결과를 step 요약에 남긴다.
2. 두 쓰기의 트랜잭션 안에서 다시 읽은 시도가 결제 대기인지 먼저 본다. 아니면 지금처럼 도메인 전이가 거부되게 두어 처음부터 다시 판정한다. 결제 대기면 그 시도의 주문을 읽어 `Order.isUnpayable(시각, deadline, false)`이면 상태를 바꾸지 않고 `PaymentException(PaymentErrorCode.ORDER_NOT_PAYABLE)`을 던진다. 세 번째 인자가 false인 것은 결제 대기인 시도가 그 주문의 활성 자리를 차지해 확인 중인 다른 시도가 없기 때문이다. `failBeforeCall`은 그 시각을 인자로 더 받고, `ApprovePaymentUseCase`가 쓰기 직전에 `LocalDateTime.now(clock)`으로 넘긴다.
3. 아래 Acceptance Criteria를 돌려 통과를 확인한다. 통합·동시성 테스트는 Docker가 필요하다.
4. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 "공통 처리를 먼저 고른다"를 따르고, 공통 처리로 둔 것은 `docs/spec-harness/implementations/F01-v4-payment-sync/common-handling-checks.md`에 적는다. 그 밖의 예외는 멈추고 보고한다.

## 주의사항

- 하지 마라: 만료를 결제 대기인지보다 먼저 보는 것. 이유: 이미 확인 중이 된 시도에 온 다른 승인 요청이 다시 주문하라는 답을 받는다(P-SCN-024, 계약 '판정 순서').
- 하지 마라: 만료 판단을 도메인 전이(`Payment.markInProgress`·`Payment.failBeforeCall`)에 만료 시점을 넘겨 따로 하는 것. 이유: "다시 주문하라"고 답하는 응답과 같은 판정(`Order.isUnpayable`)을 써야 응답과 쓰기가 갈라지지 않는다(`adr.md` ADR-L1).
- 하지 마라: 결제 상태 조회·주문 목록 같은 읽기가 상태를 저장하거나 잠금을 잡게 하는 것. 이유: `adr.md` ADR-L1이 택하지 않은 안이다.
- 하지 마라: 기존 테스트의 기대 결과를 바꾸는 것. 이유: 만료 시점 전의 승인 흐름은 그대로여야 한다. `failBeforeCall`의 인자가 바뀌어 컴파일되지 않는 기존 테스트의 호출과 대역(`ApprovePaymentUseCaseConcurrencyTest`의 `failBeforeCall(anyLong(), anyInt(), anyInt())` 등)은 인자 형태만 맞추고, 멈추는 위치와 기대 결과는 그대로 둔다. 인자 셋짜리 메서드를 따로 남기지 않는다. 컴파일된 뒤 실패하는 기존 테스트가 있으면 멈추고 보고한다.
- 하지 마라: `upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew batchTest
./gradlew concurrencyTest
```
