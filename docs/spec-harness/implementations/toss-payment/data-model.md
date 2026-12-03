# Data Model: toss-payment

> 가져온 `upstream/domain/payment.md`·`refund.md`·`order.md`가 상태·전이·불변식의 정본이다. 이 문서는 그것을 이 서버의 엔티티·필드·메서드에 어떻게 싣는지만 적는다.

---

## 용어집

```yaml
glossary:
  - term: 결제 시도
    definition: 결제창을 한 번 여는 것. 결제 시작이 만들고 승인 결과까지 담는다
    code_identifier: Payment
  - term: 결제 번호
    definition: 서버가 결제 시도마다 만들어 토스에 orderId로 보내는 값
    code_identifier: paymentNumber
    notes: 지금 코드의 paymentKey다. 토스의 paymentKey와 헷갈리지 않게 이름을 바꾼다
  - term: 결제 키
    definition: 토스가 결제창 인증 뒤 발급해 승인 요청에 실려 오는 값. 승인과 다시 확인에 쓴다
    code_identifier: pgPaymentKey
    notes: 지금 코드의 pgPaymentId 자리다. 200자까지. 승인 요청 본문과 토스 API에서는 paymentKey다
  - term: 결제 멱등 키
    definition: 웹이 결제 시작에 싣는 값. 시도를 만든 결제 시작의 키만 그 시도에 묶이고, 거부된 결제 시작의 키는 어느 시도에도 묶이지 않는다
    code_identifier: idempotencyKey
  - term: 승인 요청 시각
    definition: 승인 요청이 서킷 허락을 받아 시도가 IN_PROGRESS가 된 때. 서킷이 허락하지 않아 503으로 답한 요청은 찍지 않는다
    code_identifier: approvalRequestedAt
    notes: 지금 코드의 lastRequestedAt이다. markInProgress가 한 번만 담는다. 호출 기록 커밋이 실패해 토스를 부르지 못한 경우에도 찍혀 있다
  - term: 결제창 금액
    definition: 웹이 결제창을 열 때 쓴 금액. 승인 요청에 실려 온다
    code_identifier: windowAmount
  - term: 승인 금액
    definition: 토스가 승인한 금액
    code_identifier: approvedAmount
  - term: 다시 확인
    definition: 결제 키로 토스 결제 조회 API를 불러 그 결제의 지금 상태를 읽는 것
    code_identifier: lookup
  - term: 다시 확인한 답
    definition: 승인됨, 더는 승인될 수 없음, 끝나지 않음, 그런 결제 없음 가운데 하나
    code_identifier: PgLookupAnswer (outcome PgLookupOutcome, orderId, 금액, failure.message, 승인이면 PgApproval과 canceledAfterApproval)
    notes: PgLookupAnswer와 PgLookupOutcome(APPROVED, NOT_APPROVABLE, NOT_FINISHED, NOT_FOUND, UNANSWERED)은 domain 타입이다. usecase가 port 결과 PgLookupResult를 이 값으로 옮긴다. 결제사가 답하지 않은 경우는 다시 확인한 답이 아니며, 코드에서만 UNANSWERED로 나타낸다
  - term: 드러난 승인
    definition: 토스 승인 답이나 다시 확인한 답이 보여 준 승인. 결제 번호, 결제 키, 승인 금액, 결제수단, 거래 키를 담는다
    code_identifier: PgApproval
    notes: domain 타입이다. 정적 팩토리가 승인 금액 1 이상, 결제 번호·결제 키 있음을 검사하고 어기면 예외를 던진다. 어댑터가 먼저 거르므로 정상 경로에서는 일어나지 않는다
  - term: 받아들일 수 있는 승인
    definition: 드러난 승인 가운데 그 시도를 완료로 끝낼 수 있는 것. 판정은 아래 '받아들일 수 있는 승인 판정'
    code_identifier: ApprovalAcceptance
  - term: 승인 확정의 답
    definition: 변경 없음, 완료, 받아들이지 않음(종결 코드) 가운데 하나
    code_identifier: ApprovalDecision
    notes: domain 타입이다. ApprovalAcceptance가 만들고 PaymentApprovalService.complete·completeOtherAndFail이 돌려준다. completeOtherAndFail은 상대 시도에 대한 답과 이 시도를 바꿨는지를 함께 돌려주고, 번호에 맞는 시도가 없으면 상대 답은 변경 없음이다
  - term: 승인 뒤 취소됨
    definition: 다시 확인한 답이 승인 뒤 결제사에서 취소된 결제(CANCELED·PARTIAL_CANCELED)라는 표시
    code_identifier: canceledAfterApproval
    notes: port 결과 PgLookupResult와 domain 값 PgLookupAnswer가 같은 이름으로 담는다. 판정에는 쓰지 않고 커밋 뒤 알림에만 쓴다
  - term: 바로 실패 코드
    definition: 그 뜻만으로 승인되지 않았다는 것이 분명한 토스 거절 코드. 목록은 architecture.md에 있다
    code_identifier: TossDeclineCodes
  - term: 이유 없는 거절
    definition: 결제사가 이유를 밝히지 않은 승인 거절. 토스에서는 FORBIDDEN_REQUEST다
    code_identifier: rejectedWithoutReason
  - term: 거절 사유
    definition: 실패한 시도에 구매자에게 보이는 토스의 거절 문구. 정하는 법은 upstream domain/payment.md '거절 사유'
    code_identifier: failureReason
  - term: 확인 중
    definition: 승인 결과를 기다리거나 모르는 시도. IN_PROGRESS·UNKNOWN이며 API로는 PENDING
    code_identifier: PaymentStatus.isPending()
  - term: 받아들이지 않음
    definition: 토스가 승인했지만 받아들일 수 있는 승인이 아니어서 끝낸 시도. 돌려줄 금액만큼 환불을 접수한다
    code_identifier: PaymentStatus.REJECTED
  - term: 돌려줄 금액
    definition: 받아들이지 않음이 된 시도에서 접수한 환불 금액. 드러난 승인의 승인 금액 전부다
    code_identifier: VisibleState.refundAmount (Payment.refundOpenedAmount에서 읽는다)
  - term: 활성 시도
    definition: 한 주문의 READY·IN_PROGRESS·UNKNOWN·SUCCEEDED인 시도. 주문마다 많아야 하나다
    code_identifier: PaymentStatus.holdsActiveSlot()
    notes: DB에서는 active_order_key 유일 제약이 지킨다
  - term: 중단
    definition: 새 결제 시작이나, 주문이 결제할 수 없는 주문이 되어 결제사 승인 요청 없이 끝난 결제 시도
    code_identifier: PaymentStatus.EXPIRED
  - term: 결제할 수 없는 주문
    definition: 만료 시점이거나 그 뒤이고 확인 중인 시도가 없는 INIT 주문, 또는 CANCELED 주문. PAID 주문은 아니다
    code_identifier: Order.isUnpayable
  - term: 바깥에 보이는 상태
    definition: 응답과 조회에 싣는 결제 시도의 상태. 결제할 수 없는 주문의 결제 대기는 중단으로, 확인 중은 PENDING으로 보인다
    code_identifier: Payment.visibleState → VisibleState
  - term: 결제 방식
    definition: 결제 시작에 실어 어느 결제사로 결제할지 고르는 값
    code_identifier: PaymentPg (TOSSPAYMENTS)
    notes: API 필드는 provider, 엔티티 필드는 pg다
  - term: 결제사 장애
    definition: 서킷이 허락하지 않아 결제사 승인 요청을 보내지 않은 것. PAYMENT_PG_UNAVAILABLE(503)로 답한다
    notes: 부른 뒤의 연결 실패·읽기 시간 초과·429·5xx는 결제사 장애가 아니라 서킷 실패(gatewayFault)라 부르고, 시도는 확인 중이 된다
  - term: 환불 접수
    definition: 돌려줄 금액만큼의 환불을 READY로 만드는 것. 이번에는 토스로 보내지 않는다
    code_identifier: Refund (READY)
```

---

## Aggregate

```yaml
aggregate:
  name: Payment
  root: Payment
  purpose: 한 결제 시도의 상태와 그 시도에 드러난 토스 승인을 한 행에서 일관되게 지킨다
  members:
    - Payment — 결제 시도
  invariants:
    - 한 주문에 READY·IN_PROGRESS·UNKNOWN·SUCCEEDED인 시도는 합쳐서 하나다 (active_order_key 유일 제약)
    - 결제 번호는 시도마다 다르다 (payment_number 유일 제약)
    - 결제 멱등 키 하나는 한 회원 안에서 한 시도에 묶인다 (member_id, idempotency_key 유일 제약)
    - SUCCEEDED·REJECTED는 다시 바뀌지 않는다
    - FAILED·EXPIRED는 REJECTED로만 바뀐다
    - REJECTED와 SUCCEEDED인 시도의 pgPaymentKey와 approvedAmount는 드러난 승인의 값이다
    - 환불은 Payment를 거쳐서만 열린다. 열린 환불 금액의 합은 승인 금액을 넘지 않는다 (refundOpenedAmount와 Payment 버전이 지킨다)
    - IN_PROGRESS·UNKNOWN인 시도에는 approvalRequestedAt이 있다 (markInProgress만 담고, 한 번만 담는다)
    - REJECTED인 시도에는 돌려줄 금액만큼의 환불이 있다 (reject가 전이와 함께 환불을 만들어 돌려주고, PaymentApprovalService가 같은 트랜잭션에서 저장한다)
  states: [READY, IN_PROGRESS, UNKNOWN, SUCCEEDED, FAILED, REJECTED, EXPIRED]
  transitions:
    - "READY -> EXPIRED : 같은 주문의 새 결제 시작 (expire(SUPERSEDED)) / 주문 만료 배치 (tryExpire(ORDER_EXPIRED)) / 기존 주문 포기(F07) (tryExpire, 종결 코드는 F07이 정한다). tryExpire는 IN_PROGRESS·UNKNOWN·SUCCEEDED면 바꾸지 않고 거짓을 돌려준다"
    - "READY -> FAILED : 결제창 금액이 주문 금액과 다름 (failBeforeCall(windowAmount, orderAmount): WINDOW_AMOUNT_MISMATCH. 두 금액이 같으면 바꾸지 않는다)"
    - "READY -> IN_PROGRESS : 승인 호출 직전 (markInProgress(pgPaymentKey, approvalRequestedAt))"
    - "IN_PROGRESS -> UNKNOWN : 판단할 수 없는 승인 답 (markUnknown(rejectedWithoutReason, failureReason). IN_PROGRESS가 아니면 바꾸지 않고 거짓을 돌려준다)"
    - "IN_PROGRESS -> FAILED : 바로 실패 코드 (decline(failureReason): PG_DECLINED. IN_PROGRESS가 아니면 바꾸지 않고 거짓을 돌려준다)"
    - "IN_PROGRESS|UNKNOWN -> FAILED : 다시 확인한 답이 실패를 정함 (failByLookup(closeCode, PgLookupAnswer, closeDetail): 이 결제 번호로 더는 승인될 수 없음 PG_DECLINED / 다른 결제 번호로 더는 승인될 수 없음, 이유 없는 거절 뒤 번호·금액 다름 PAYMENT_KEY_MISMATCH / 10분 뒤 그런 결제 없음 PG_PAYMENT_NOT_FOUND. 답의 orderId와 failure.message로 거절 사유를 정한다. 확인 중이 아니면 바꾸지 않고 거짓을 돌려준다)"
    - "IN_PROGRESS|UNKNOWN -> FAILED : 이 시도로 보낸 결제 키의 승인이 다른 결제 번호의 것으로 드러남 (failByRevealedOther(PgApproval): PAYMENT_KEY_MISMATCH. 승인 답이든 다시 확인한 답이든 이 메서드다. 거절 사유를 비우고 드러난 값을 closeDetail에 남긴다. 확인 중이 아니면 바꾸지 않고 거짓을 돌려준다. 드러난 승인의 결제 번호가 이 시도의 것이면 IllegalStateException으로 거부한다)"
    - "IN_PROGRESS|UNKNOWN -> SUCCEEDED : 이 결제 번호의 받아들일 수 있는 승인 (succeed(PgApproval): pgPaymentKey·approvedAmount·거래 키를 드러난 승인의 값으로 쓴다. 드러난 승인의 결제 번호가 이 시도의 것이 아니면 IllegalStateException으로 거부한다)"
    - "READY|IN_PROGRESS|UNKNOWN|FAILED|EXPIRED -> REJECTED : 이 결제 번호의 받아들일 수 없는 승인 (reject(closeCode, PgApproval): 같은 값을 쓰고, 바꿨으면 드러난 승인의 승인 금액 전부를 돌려줄 금액으로 한 환불을 만들어 돌려준다. SUCCEEDED·REJECTED면 바꾸지 않고 빈 값을 돌려준다. 드러난 승인의 결제 번호가 이 시도의 것이 아니면 IllegalStateException으로 거부한다)"
  transition_rejection: 위 transitions 줄이 정본이다. 줄에 적은 상태에서는 바꾸지 않았다는 값(거짓이나 빈 값)을 돌려주고, 이 값은 전이 메서드 안의 결제 번호 대조(isApprovalOf)의 IllegalStateException보다 먼저 정해진다. 주문 대조(belongsTo)는 전이 밖에서 승인 확정이 판정·전이보다 먼저 부른다. 줄에 적지 않은 상태에서 할 수 없으면 PaymentException(PAYMENT_STATUS_TRANSITION_NOT_ALLOWED)을 던진다. 다시 판정하는 신호는 이것이다(ADR-L9)
  public_methods_kept:
    - start, requireSameRequest, visibleState, 위 전이 메서드
    - isApprovalOf(PgApproval) (드러난 승인의 결제 번호가 이 시도의 것인가. 승인 답의 분기와 PgLookupVerdict가 함께 쓴다)
    - belongsTo(orderId) (이 시도가 그 주문의 것인가. 승인 확정의 두 메서드가 잠근 주문과 읽은 시도를 대조하고, 아니면 IllegalStateException)
    - openRefund·remainingRefundableAmount (구매자 주문 취소)
    - recordReconciled, recordNotified (대사·통지 배치)
  removed_methods:
    - reclaim, PaymentService.failAndReclaim (READY를 확인 중으로 바꾸던 전이)
    - recordRequested, recordRetryableFailure, pgIdempotencyKey (승인을 다시 보내던 시도 번호에 딸린 것)
    - recordApproval (succeed·reject 안의 private 메서드로 넣는다), recordRefundSuccess (환불 성공을 반영하던 것)
    - fail(closeCode, closeDetail) (decline·failByLookup·failByRevealedOther로 나눈다)
    - openRejectionRefund (reject 안으로 넣어, 받아들이지 않음 환불을 여는 길을 reject 하나로 둔다)
  references_by_id:
    - Order (orderId)
    - Member (memberId)
```

```yaml
aggregate:
  name: Refund
  root: Refund
  purpose: 결제 시도 하나에서 얼마를 왜 돌려주는지를 지킨다. 이번에는 접수만 한다
  members:
    - Refund — 환불 사건
  invariants:
    - 환불 금액은 열릴 때 정해지고 바뀌지 않는다
    - 새 환불은 Payment.reject·openRefund로만 만든다. usecase가 Refund.open을 직접 부르지 않는다
  states: [READY, IN_PROGRESS, UNKNOWN, SUCCEEDED, MANUAL_REVIEW]
  transitions:
    - "- -> READY : 받아들이지 않음 접수 / 구매자 주문 취소"
  removed_methods:
    - READY 뒤로 옮기던 전이(Refund와 RefundService의 markInProgress·recordRequested·complete·markUnknown·flagForReview·recordRetryableFailure·recordReconciled). 보내는 코드가 없어 부르는 곳이 없다. 상태 값은 남긴다
  references_by_id:
    - Payment (paymentId)
```

Order aggregate에 새 전이를 더하지 않는다. 결제 전 → 결제 완료는 지금의 `completePayment`를 승인 확정이 같은 트랜잭션에서 건다('받아들일 수 있는 승인 판정'). 결제할 수 없는 주문인지 판정하는 규칙만 더한다(아래 '주문 결제 가능 판정').

---

## Payment 필드 변경

| 지금 | 바뀐 뒤 | 이유 |
| --- | --- | --- |
| `paymentKey` | `paymentNumber` | 토스의 `paymentKey`와 이름이 겹친다 (P-FR-001) |
| `pgPaymentId` (64) | `pgPaymentKey` (200) | 토스 결제 키는 200자까지다 (P-FR-001, P-FR-004) |
| `lastRequestedAt` | `approvalRequestedAt` | 승인을 다시 보내지 않아 한 번만 찍힌다. 10분 규칙이 이 값을 읽는다 |
| `attemptSeq` | 지운다 | 승인을 다시 보내지 않아 시도 번호가 오르지 않는다. 토스 멱등키는 결제 번호를 그대로 쓴다 |
| `pg` = `NAVERPAY` | `TOSSPAYMENTS` | P-FR-002 |
| — | `failureReason` (510) | 구매자에게 보이는 거절 사유. 토스 `message`·`failure.message` 최대 길이가 510자다 |
| — | `rejectedWithoutReason` | 승인 답이 이유 없는 거절이었나. 다시 확인 뒤 번호·금액이 다를 때 실패로 끝내는 근거다 |
| `closeDetail` (255) | `closeDetail` (1000) | 조사용. 응답에 쓰지 않는다. 드러난 결제 번호와 결제 키, 토스 오류 코드와 문구를 담는다. 가장 긴 조합도 1000자 안이라 자르지 않는다 |

### 종결 코드 (`PaymentCloseCode`)

| 상태 | 코드 | 언제 |
| --- | --- | --- |
| FAILED | `PG_DECLINED` | 바로 실패 코드를 받았거나, 다시 확인이 이 시도의 결제 번호로 더는 승인될 수 없다고 답했다 |
| FAILED | `WINDOW_AMOUNT_MISMATCH` | 결제창 금액이 주문 금액과 달라 승인을 보내지 않았다 |
| FAILED | `PAYMENT_KEY_MISMATCH` | 결제 키가 다른 결제 번호의 것이다(그 번호의 승인이 드러났거나, 그 번호로 더는 승인될 수 없다는 답). 이유 없는 거절 뒤 다시 확인한 번호·금액이 다르고 승인되지 않은 경우도 여기다 |
| FAILED | `PG_PAYMENT_NOT_FOUND` | 승인 요청 시각부터 10분이 지난 뒤 다시 확인에서 그런 결제가 없다는 답을 받았다 |
| REJECTED | `AMOUNT_MISMATCH` | 승인 금액이 주문 금액과 다르다 |
| REJECTED | `METHOD_NOT_ALLOWED` | 결제수단이 카드나 간편결제가 아니다 |
| REJECTED | `ATTEMPT_NOT_PENDING` | 승인이 드러났을 때 시도가 결제 대기·실패·중단이었다 |
| REJECTED | `ORDER_NOT_INIT` | 주문이 결제 전이 아니다. 지금 코드의 `ORDER_NOT_PAYABLE`이다 |
| EXPIRED | `SUPERSEDED` | 같은 주문의 새 결제 시작 |
| EXPIRED | `ORDER_EXPIRED` | 주문 만료 |

지우는 코드: `PG_UNAVAILABLE`(보낸 뒤 장애는 확인 중이다), `UNCONFIRMED_CLOSED`(승인을 다시 보내지 않는다), `SESSION_TIMEOUT`(결제 대기를 시도의 나이로 끝내던 `ExpirePaymentUseCase`를 지운다).

### 받아들일 수 있는 승인 판정

도메인 정책 `ApprovalAcceptance`가 시도 상태, 주문이 결제 전(INIT)인지, 주문 금액, 드러난 승인(`PgApproval`)을 받아 셋 중 하나(`ApprovalDecision`)를 돌려준다. 주문 쪽 값은 `PaymentApprovalService`가 잠근 주문에서 읽어 넘기므로 결제 domain은 주문 타입을 모른다. upstream의 '같은 주문에 다른 시도의 완료가 없다'는 따로 보지 않는다. 활성 시도가 주문마다 하나라 다른 완료가 있으면 이 시도는 확인 중일 수 없어 아래 받아들이지 않음에 먼저 걸린다.

1. 시도가 SUCCEEDED·REJECTED면 **변경 없음**. 시도·주문·환불을 바꾸지 않는다.
2. 위 표의 REJECTED 코드를 표 순서대로 보고, 처음 걸린 것이 있으면 **받아들이지 않음(코드)**. 그 코드가 환불 사유가 된다.
3. 그 밖이면 **완료**.

승인 확정(`PaymentApprovalService.complete`, 다른 번호면 `completeOtherAndFail`)이 주문 행을 잠근 뒤 같은 트랜잭션에서 처음으로 결제를 읽고 이 정책을 부른다. 답이 완료면 `succeed`와 잠근 주문의 `completePayment`(INIT → PAID)를, 받아들이지 않음이면 `reject`를 부르고, `reject`가 돌려준 환불이 있으면 저장한 뒤 그 답을 돌려준다. usecase는 이 답으로 커밋 뒤 할 일을 정한다. 승인 요청 흐름과 대사 배치가 같은 승인 확정을 쓴다(`architecture.md` '승인 요청 흐름').

### 거절 사유를 정하는 법

upstream `domain/payment.md`의 '거절 사유'를 이렇게 싣는다. `failureReason`은 `Payment`의 전이 메서드 안에서만 담거나 비운다.

1. 승인 답이 바로 실패 코드면 그 `message`를 `failureReason`에 담고 FAILED로 끝낸다.
2. 승인 답이 판단할 수 없는 답이면, 거절 사유로 쓸 수 있는 문구가 있을 때만 `failureReason`에 담아 둔다. 쓸 수 있는 문구인지는 토스 어댑터가 정한다(architecture.md '토스 응답 나누기').
3. 다시 확인한 답에 `orderId`가 있고 그것이 이 시도의 결제 번호가 아니면 `failureReason`을 비운다. 답에 `orderId`가 없으면 비우지 않는다.
4. 다시 확인으로 FAILED가 될 때 `failureReason`이 비어 있고 답의 `orderId`가 이 시도의 것이면 `failure.message`를 담는다.
5. 그런 결제가 없다는 답의 문구는 담지 않는다.

---

## 다시 확인한 답으로 정하는 규칙

도메인 정책 `PgLookupVerdict`가 시도의 지금 값, 다시 확인한 답(`PgLookupAnswer`), 다시 확인을 보내기 직전에 읽은 시각만 보고 다음 할 일을 domain 값 `PgLookupAction`으로 돌려준다. 입력은 모두 domain 타입이다. 시도가 확인 중이 아니면 '이 결제 번호의 승인'만 승인 확정으로 넘기고, 그 밖은 아무것도 하지 않는다.

| 다시 확인한 답 | 조건 | 할 일 |
| --- | --- | --- |
| 승인됨 | `orderId`가 이 시도의 결제 번호 | 시도 상태와 상관없이 승인 확정으로 넘긴다 ('받아들일 수 있는 승인 판정') |
| 승인됨 | `orderId`가 다른 결제 번호 | 그 결제 번호의 시도를 승인 확정으로 넘기고, 같은 트랜잭션에서 이 시도를 FAILED(`PAYMENT_KEY_MISMATCH`)로 끝낸다. 그 번호의 시도가 없으면 이 시도만 FAILED로 끝내고 `closeDetail`에 드러난 값을 남긴다. 운영자 알림은 커밋 뒤에 보내며 빠질 수 있다(`architecture.md` '다시 확인 흐름') |
| 더는 승인될 수 없음 | `orderId`가 이 시도의 것 | FAILED(`PG_DECLINED`) |
| 더는 승인될 수 없음 | `orderId`가 다른 결제 번호 | FAILED(`PAYMENT_KEY_MISMATCH`) |
| 끝나지 않음 | `rejectedWithoutReason`이고 `orderId`나 금액이 보낸 것과 다르다 | FAILED(`PAYMENT_KEY_MISMATCH`) |
| 끝나지 않음 | 그 밖 | 확인 중으로 둔다 |
| 그런 결제 없음 | 다시 확인을 보낸 시각이 `approvalRequestedAt` + 10분보다 뒤 | FAILED(`PG_PAYMENT_NOT_FOUND`) |
| 그런 결제 없음 | 그 시각이거나 그 전 | 확인 중으로 둔다 |
| (결제사가 답하지 않음, `UNANSWERED`) | — | 확인 중으로 둔다 |

---

## 주문 결제 가능 판정

`Order`에 `isUnpayable(LocalDateTime now, OrderPaymentDeadline deadline, boolean hasPendingPayment)`를 둔다.

- 참: CANCELED 주문, 또는 `now`가 `deadline.expiresAt(createdAt)`이거나 그 뒤이고 확인 중인 시도가 없는 INIT 주문. 만료 시점과 같은 시각은 이미 결제할 수 없다(upstream의 '만료 시점 전'에만 새 시도를 만든다).
- 거짓: 그 밖. PAID 주문도 거짓이다.

`hasPendingPayment`는 그 주문의 활성 시도가 확인 중(IN_PROGRESS·UNKNOWN)인지다. 결제 요청 판정은 활성 시도를 읽어 넘기고, 주문 목록·상세는 READY인 마지막 시도에만 이 판정을 써서 그때의 활성 시도인 그 READY 행으로 거짓을 넘긴다(`architecture.md` '주문 목록·상세의 결제 상태'). 예: 중단된 시도 A와 확인 중인 시도 B가 있는 주문은 만료 시점이 지나도 결제할 수 없는 주문이 아니어서, A로 온 승인 요청은 `PAYMENT_ATTEMPT_CLOSED`다(F01-SCN-035).

주문을 결제할 수 없게 만드는 길(주문 만료, 기존 주문 포기)은 같은 트랜잭션에서 그 주문의 READY 시도를 중단으로 끝낸다. 그래야 승인 요청의 `markInProgress`가 낙관 락에 져서 다시 판정하고 `ORDER_NOT_PAYABLE`을 받는다. 주문 만료 배치는 지금 그렇게 하고, 기존 주문 포기는 F07이 이 제약대로 만든다. 결제 대기는 시도의 나이로 끝나지 않는다.

`OrderPaymentDeadline`은 결제 기한(`order.expiration.minutes`, 기본 60분)을 담는 order domain(`order/domain/`)의 정책 하나다. 주문 만료 배치도 이 정책으로 대상의 기준 시각을 얻고, `ExpireOrderService`는 대상 주문마다 READY 시도가 있든 없든 활성 시도가 확인 중인지로 `hasPendingPayment`를 구해 먼저 `isUnpayable`로 다시 확인한다. 거짓이면 아무것도 바꾸지 않는다. 예: READY 없이 확인 중 시도만 있는 만료 주문은 취소되지 않는다. 참이면 READY 시도가 있을 때 `tryExpire`로 끝내고 주문을 취소한다. 만료 시점 계산이 이 정책 밖에 따로 있지 않다. 이 정책은 annotation이 없는 도메인 객체이고, `order/application/config`가 설정을 읽어 bean으로 등록한다.

결제 시작의 "결제할 수 없는 주문" 판정, 승인 요청의 "결제할 수 없는 주문" 판정, 바깥에 보이는 상태가 이 판정을 쓴다.

## 요청을 받을 때 판정

upstream `domain/payment.md` '요청을 받을 때'의 상태 판정을 도메인 정책 둘에 둔다. 둘 다 domain enum을 돌려주고, usecase가 그것을 오류 코드나 다음 단계로 옮긴다. usecase와 tx 서비스는 상태로 따로 가르지 않는다.

- `PaymentStartPolicy(orderPaid, activeAttempt, orderUnpayable)`: 결제 완료 → 이미 결제됨, 확인 중인 시도 있음 → 결과 대기, 결제할 수 없음 → 결제 불가, 그 밖 → 새 시도.
- `ApprovalRequestPolicy(attempt, orderUnpayable)`: READY·EXPIRED가 아님 → 지금 상태, 결제할 수 없음 → 결제 불가, EXPIRED → 끝난 시도, 그 밖 → 진행.

## 바깥에 보이는 상태

`Payment.visibleState(boolean orderUnpayable)`가 domain 값 `VisibleState(status, failureReason, refundAmount)`를 돌려준다. `refundAmount`는 `refundOpenedAmount`에서 읽는다. 결제 시작, 승인 요청, 결제 상태 조회의 usecase는 모두 이 값을 응답 DTO `PaymentView`로 옮기고, 주문 목록·상세도 이 값으로 결제 상태를 낸다(`architecture.md` '주문 목록·상세의 결제 상태').

| 시도 | 주문 | 보이는 상태 | 함께 싣는 것 |
| --- | --- | --- | --- |
| READY | 결제할 수 없음 | `EXPIRED` | — |
| READY | 그 밖 | `READY` | — |
| IN_PROGRESS·UNKNOWN | — | `PENDING` | — |
| SUCCEEDED | — | `SUCCEEDED` | — |
| FAILED | — | `FAILED` | 거절 사유가 있으면 `failureReason` |
| REJECTED | — | `REJECTED` | `refundAmount`(접수한 환불 금액) |
| EXPIRED | — | `EXPIRED` | — |

만료되거나 포기된 주문의 READY 행은 그 길이 같은 트랜잭션에서 끝낸다. 결제 시작과 주문 만료가 겹친 주문에는 READY 행이 남을 수 있는데, 위 표대로 중단으로 보이고 승인 요청은 결제할 수 없는 주문으로 거부되므로 그대로 둔다(P-SCN-015).
