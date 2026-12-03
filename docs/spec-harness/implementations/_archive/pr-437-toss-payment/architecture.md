# Architecture: toss-payment

> 레이어 배치와 `@Transactional` 위치는 `docs/conventions/package-structure.md`를 따른다. 이 문서는 이번에 생기고 바뀌고 지워지는 것과 흐름만 적는다.

---

## 바뀌는 것 한눈에

| 레이어 | 생기거나 바뀌는 것 | 지우는 것 |
| --- | --- | --- |
| presentation | `PaymentController`에 승인 요청·결제 상태 조회를 더한다. 응답은 계약의 `Payment`·`PaymentStart` 형태 | `NaverPayController`와 요청 DTO, `ExpirePaymentUseCase`를 부르는 스케줄, 인증 예외 목록(`TokenAuthenticationFilter`의 `WHITELIST`)의 `/payments/naverpay/return` |
| application | `ReconcilePaymentUseCase`·`StartPaymentUseCase`·`NotifyPaymentUseCase`·`PaymentApprovalService`(`complete`·`completeOtherAndFail`)를 고친다. 주문 목록·상세의 `OrderQueryService`·`OrderPaymentReader`가 바깥에 보이는 상태를 쓰게 고친다. `ApprovePaymentUseCase`(승인 요청 흐름), `GetPaymentUseCase`, `ResolveLookupUseCase`를 새로 둔다. 응답 DTO `PaymentView` | `RequestApprovalUseCase`·`ConfirmApprovalUseCase`·`ClosePaymentUseCase`와 그 결과 타입 `ApprovalOutcome`·`RejectionResult`·`RejectionAnomaly`(받아들이지 않음 전이와 환불 접수는 `PaymentApprovalService`만 한다), `PaymentProviderConfigReader`·`PaymentProviderConfig`, `ExecuteRefundUseCase`, `DispatchRefundUseCase`, `ReconcileRefundUseCase`, `ExpirePaymentUseCase`, `PaymentIdempotencyStore`, `PgHistory*`, `PgRefundResult`, `PgOutcome`, `ApprovalStatus`·`ApprovalResult`, `PaymentService`의 `failAndReclaim`·`reject`·`recordRequested`·`recordRetryableFailure`·`expire`, `RefundService`의 READY 뒤 전이 일곱 개(`markInProgress`·`recordRequested`·`complete`·`markUnknown`·`flagForReview`·`recordRetryableFailure`·`recordReconciled`) |
| domain | `Payment` 필드·전이 메서드·`visibleState`, `PaymentCloseCode`, `RefundReason`, 정책 `PaymentStartPolicy`·`ApprovalRequestPolicy`·`PgLookupVerdict`·`ApprovalAcceptance`, 값 `PgLookupAnswer`·`PgLookupOutcome`·`PgLookupAction`·`PgApproval`·`PgMethod`·`VisibleState`, `PaymentPostProcessPolicy`의 통지 기준(승인 요청 시각으로), 주문 쪽 `OrderPaymentDeadline`·`Order.isUnpayable` | `data-model.md` 'Aggregate'의 `removed_methods`, `SESSION_TIMEOUT` 등 지운 종결 코드, `Order.checkPayable`(`PaymentStartPolicy`가 대신한다)과 그것만 쓰던 주문 오류 코드 `ORDER_PAYMENT_NOT_ALLOWED`, `PaymentRepository.saveFlushed`(앞 시도를 끝내는 저장은 `saveChecked`가 쓰기 순서도 함께 지킨다), `PaymentPostProcessPolicy`의 결제 대기 만료 기준(`expireThreshold`·`createdBeforeForExpire`)과 그 대상 조회 `PaymentRepository.findExpireTargets` |
| common | 판정 시각을 읽는 `Clock` 빈(`common/time/ClockConfig`). 승인 요청과 다시 확인이 이 시계로 시각을 읽어, 테스트가 '승인 요청 뒤 10분이 지나야 그런 결제 없음을 실패로 본다'는 경계를 정확히 만든다 | |
| infrastructure | `infrastructure/pg/toss/`(어댑터·HTTP 클라이언트·응답 나누기·설정), 호출 기록 가리기 | `infrastructure/pg/naverpay/` 전체, `PaymentProviderConfigAdapter`, `RedisPaymentIdempotencyStore` |

결제사 전용 타입은 `infrastructure/pg/toss/` 밖으로 나가지 않는다. 바깥은 `PaymentGatewayPort`와 그 결과 타입만 안다.

---

## 결제사 port

```java
public interface PaymentGatewayPort {
    PgApproveResult approve(Payment payment, int amount);          // POST /v1/payments/confirm
    PgLookupResult lookup(String pgPaymentKey, PgCallSource source); // GET /v1/payments/{paymentKey}
}
```

| 결과 | 갈래 | 담는 것 |
| --- | --- | --- |
| `PgApproveResult` | `APPROVED` | `PgPaymentSnapshot`(결제 번호, 결제 키, 승인 금액, 결제수단, 거래 키) |
| | `DECLINED` | 거절 사유 |
| | `UNDETERMINED` | 답을 받았나, 이유 없는 거절인가, 거절 사유로 쓸 문구(없을 수 있다) |
| `PgLookupResult` | `FOUND` | `PgPaymentSnapshot` + 상태(`APPROVED`·`NOT_APPROVABLE`·`NOT_FINISHED`) + `failure.message` + 승인 뒤 취소됨(`canceledAfterApproval`) |
| | `NOT_FOUND` | — |
| | `UNANSWERED` | — |

둘 다 `gatewayFault`(서킷이 실패로 셀 값)를 담고, 승인 결과는 `callRecord`(호출 기록에 담을 값)도 담는다. 결제 키 조회는 호출 기록에 남기지 않는다. 어댑터는 예외를 던지지 않는다.

결제수단은 `PgMethod`(`CARD`, `EASY_PAY`, `OTHER`)로 옮긴다. 토스 `method`가 `카드`면 `CARD`, `간편결제`면 `EASY_PAY`, 그 밖과 빈 값은 `OTHER`다.

port 결과는 application 타입이다. usecase가 `PgPaymentSnapshot`을 domain 값 `PgApproval`로, `PgLookupResult`를 `PgLookupAnswer`로 옮겨 도메인 정책에 넘긴다.

---

## 토스 응답 나누기

토스 어댑터 한 곳에서 나눈다.

### 승인 답

| 토스 답 | 갈래 | 거절 사유로 담는 문구 | 서킷 실패 |
| --- | --- | --- | --- |
| 200, `status` `DONE`, 승인 금액이 1 이상, 결제 번호·결제 키가 있음 | `APPROVED` | — | 아니다 |
| 200인데 위가 아니거나 본문을 못 읽음 | `UNDETERMINED`(답 받음) | 없음 | 아니다 |
| 바로 실패 코드 29개 (아래) | `DECLINED` | `message` | 아니다 |
| `FORBIDDEN_REQUEST` | `UNDETERMINED`, 이유 없는 거절 | 없음 | 아니다 |
| `NOT_FOUND_PAYMENT`, `NOT_FOUND_PAYMENT_SESSION`, `ALREADY_PROCESSED_PAYMENT` | `UNDETERMINED`(답 받음) | 없음 | 아니다 |
| 우리 요청·키 오류: `UNAUTHORIZED_KEY`, `INVALID_API_KEY`, `INVALID_REQUEST`, `INVALID_REQUIRED_PARAM`, `INVALID_IDEMPOTENCY_KEY` | `UNDETERMINED`(답 받음) | 없음 | 아니다 |
| 그 밖의 4xx (`PROVIDER_ERROR`, `EXPIRED_PAYMENT`, 목록에 없는 코드 포함) | `UNDETERMINED`(답 받음) | `message` | 아니다 |
| 429, 5xx | `UNDETERMINED`(답 받음) | 없음 | 그렇다 |
| 연결 실패, 읽기 시간 초과 | `UNDETERMINED`(답 못 받음) | 없음 | 그렇다 |

바로 실패 코드: `REJECT_CARD_COMPANY`, `REJECT_ACCOUNT_PAYMENT`, `INVALID_REJECT_CARD`, `INVALID_STOPPED_CARD`, `INVALID_CARD_LOST_OR_STOLEN`, `USER_ACCOUNT_ON_HOLD`, `INVALID_CARD`, `INVALID_CARD_NUMBER`, `INVALID_CARD_EXPIRATION`, `INVALID_CARD_PASSWORD`, `INVALID_CARD_IDENTITY`, `INVALID_CARD_COMPANY`, `INVALID_PASSWORD`, `INVALID_EASY_PAY`, `NOT_SUPPORTED_CARD_TYPE`, `NOT_SUPPORTED_METHOD`, `NOT_SUPPORTED_MONTHLY_INSTALLMENT_PLAN`, `NOT_ALLOWED_INSTALLMENT_BELOW_AMOUNT`, `NOT_ALLOWED_POINT_USE`, `INVALID_CARD_INSTALLMENT_AMOUNT`, `EXCEED_MAX_AMOUNT`, `EXCEED_MAX_PAYMENT_AMOUNT`, `EXCEED_MAX_DAILY_PAYMENT_COUNT`, `EXCEED_MAX_ONE_DAY_WITHDRAW_AMOUNT`, `EXCEED_MAX_ONE_TIME_WITHDRAW_AMOUNT`, `EXCEED_UNKNOWN_CASE`, `EXCEED_MAX_AUTH_COUNT`, `BELOW_MINIMUM_AMOUNT`, `PAY_PROCESS_CANCELED`.

### 다시 확인 답

| 토스 답 | 갈래·상태 |
| --- | --- |
| 200, `DONE`·`CANCELED`·`PARTIAL_CANCELED`, 승인 금액이 1 이상, 결제 번호·결제 키가 있음 | `FOUND`, `APPROVED`. `CANCELED`·`PARTIAL_CANCELED`면 승인 뒤 취소됨 |
| 200, `ABORTED`·`EXPIRED`, 결제 번호가 있음 | `FOUND`, `NOT_APPROVABLE` |
| 200, `READY`·`IN_PROGRESS`·`WAITING_FOR_DEPOSIT`, 결제 번호가 있음 | `FOUND`, `NOT_FINISHED` |
| 404 `NOT_FOUND_PAYMENT` | `NOT_FOUND` |
| 그 밖 (위 조건을 못 채운 200, 다른 4xx, 429, 5xx, 연결 실패, 읽기 시간 초과, 본문을 못 읽음) | `UNANSWERED`. 429·5xx·연결 실패·읽기 시간 초과만 서킷 실패 |

승인 금액은 토스 응답의 `totalAmount`다. 취소 뒤 남은 금액 `balanceAmount`는 판정에 쓰지 않는다(P-SCN-022). 승인 금액이 0 이하이거나 결제 번호·결제 키가 빈 승인은 정상 경로에서 나올 수 없는 값이라 확정하지 않는다(`docs/conventions/exception.md` '결제 결과 UNKNOWN').

`CANCELED`·`PARTIAL_CANCELED`는 승인 뒤 취소된 결제라 승인으로 읽는다. 이번 작업은 취소를 보내지 않으므로 밖에서 취소된 것이다. `ResolveLookupUseCase`는 답이 승인 뒤 취소됨이고 승인 확정이 '완료'를 돌려줬으면 커밋 뒤 `NotificationPort`로 많아야 한 번 알린다. 알림 여부는 주문 행을 잠근 뒤 읽은 결과인 승인 확정의 답으로 정하므로, 요청 안의 다시 확인과 대사가 겹쳐도 알림은 하나다. 다른 결제 번호의 승인으로 드러나 `completeOtherAndFail`이 상대 시도를 완료로 바꾼 때도 같다(P-FR-011, P-SCN-022). 커밋 뒤 서버가 멈추거나 커밋 결과를 모르면 알림은 빠지고 시도에는 흔적이 남지 않는다. 밖에서 취소된 결제를 환불과 주문에 반영하는 일은 F02가 정할 일이라 이번에는 이를 받아들인다(ADR-L2). 토스 어댑터의 이 분기에 그 일이 남았다는 주석을 문장으로 둔다.

---

## 승인 요청 흐름

판정 순서는 upstream `domain/payment.md`의 '요청을 받을 때'다. 트랜잭션 안에서 토스를 부르지 않는다.

1. 본문이 계약의 형식이 아니면 `INVALID_REQUEST`. 본문이 맞고 경로의 결제 번호 형식이 다르면 `PAYMENT_NOT_FOUND`.
2. 결제 번호와 회원으로 시도를 찾는다. 없으면 `PAYMENT_NOT_FOUND`.
3. 시도가 READY도 EXPIRED도 아니면 바깥에 보이는 상태를 200으로 돌려준다.
4. 주문이 결제할 수 없으면 `ORDER_NOT_PAYABLE`. 시도가 EXPIRED면 `PAYMENT_ATTEMPT_CLOSED`. 3과 4는 도메인 정책 `ApprovalRequestPolicy` 하나가 시도와 주문이 결제할 수 없는지로 정한다.
5. `failBeforeCall(windowAmount, orderAmount)`가 두 금액이 다르면 FAILED로 바꾼다. 바꿨으면 커밋하고 200 FAILED.
6. 서킷 허락을 받는다. 허락하지 않으면 `PAYMENT_PG_UNAVAILABLE`(503)이고 시도는 READY 그대로다.
7. `markInProgress`(결제 키·승인 요청 시각)를 따로 커밋한다.
8. 호출 기록 행을 따로 커밋한 뒤, 6에서 받은 허락으로 토스 승인을 부른다. 호출 기록 커밋이 실패하면 부르지 않고 10으로 간다. 시도는 IN_PROGRESS로 남아 대사가 유예 뒤 결제 키로 조회해 끝낸다. 답을 받으면 호출 기록의 결과를 판정 반영과 다른 트랜잭션에서 채운다. 이 쓰기가 실패해도 판정과 응답은 바뀌지 않고 ERROR 로그만 남는다.
9. 답에 따라:
   - `APPROVED`: 답의 결제 번호가 이 시도의 것이면(`Payment.isApprovalOf`) 승인 확정, 아니면 다시 확인한 답이 다른 결제 번호의 승인일 때와 같이 `completeOtherAndFail`로 처리한다('다시 확인 흐름').
   - `DECLINED`: FAILED(`PG_DECLINED`, 거절 사유).
   - `UNDETERMINED`: `markUnknown`으로 UNKNOWN과 이유 없는 거절 여부·거절 사유를 커밋한다. 답을 받았으면 그 자리에서 한 번 다시 확인한다. 답을 못 받았으면 다시 확인하지 않는다. `markUnknown`을 커밋하지 못해도 답을 받았으면 다시 확인하고, 시도는 IN_PROGRESS에서 다시 확인한 답으로 끝난다(ADR-L9).
10. 시도와 주문을 다시 읽어 바깥에 보이는 상태를 200으로 돌려준다. 다시 읽기 자체가 실패하면 `INTERNAL_ERROR`다. 시도는 7에서 커밋한 IN_PROGRESS 이상으로 남아 대사가 유예 뒤 결제 키로 조회해 끝낸다(ADR-L9).

**경합에 졌다**의 정의와 다시 하는 실패, 횟수와 대기, 다 졌거나 다시 하지 않는 실패(데드락, 락 대기 시간 초과, 그 밖의 커밋 실패)를 만났을 때의 처리는 ADR-L9 '결정 내용'이 정본이다. 아래 흐름은 그것을 가리킨다.

- 결제사를 부르기 전(5, 7)에 지면 부르지 않고 2부터 다시 판정한다. 진 요청은 이긴 쪽이 커밋한 상태로 다시 판정한 결과를 받는다. 예를 들어 주문 만료에 졌으면 `ORDER_NOT_PAYABLE`, 새 결제 시작에 졌으면 `PAYMENT_ATTEMPT_CLOSED`, 아직 확인 중인 다른 승인 요청에 졌으면 200 PENDING이다(P-SCN-001, P-SCN-013, P-SCN-014). READY 행을 바꾸는 전이는 모두 상태를 바꾸므로 다시 판정은 3·4에서 끝난다. 다 졌거나 다시 하지 않는 실패를 만나면 `INTERNAL_ERROR`다.
- 결제사를 부른 뒤(9)의 반영(`decline`·`markUnknown`·승인 확정·다시 확인)은 같은 답으로 다시 판정한다. 바꿀지는 도메인이 정한다. 다 졌거나 다시 하지 않는 실패를 만나면 시도를 확인 중으로 두고 10으로 간다. `markUnknown`만은 9의 다시 확인으로 간다(P-SCN-021).

**다 졌을 때의 예외와 로그**: 결제사를 부르기 전에 다 지면 usecase가 `CustomException(CommonErrorCode.INTERNAL_ERROR, 마지막 예외)`를 던진다. 낙관 락 충돌을 그대로 던지면 공통 처리가 409로 답하기 때문이다. 다시 하지 않는 실패는 바꾸지 않고 공통 처리에 맡긴다(`common-handling-checks.md`). 흐름이 잡아 삼키는 예외는 삼키는 자리가 로그를 남긴다. 다시 판정해 풀린 경합은 INFO, 결제사를 부른 뒤 다 졌거나 다시 하지 않는 실패로 시도를 확인 중에 둔 것은 ERROR와 전체 stack이다(`docs/conventions/logging.md` '흐름이 잡아 삼켜 끝단에 닿지 않는 예외').

**서킷 허락**: 결제사를 부를 때마다 받은 허락은 부르면 결과로 보고하고, 부르지 않고 끝나면 돌려준다. 승인 호출과 다시 확인 호출에 똑같이 적용된다.

승인 확정은 `PaymentApprovalService.complete(paymentId, orderId, PgApproval)`가 한 트랜잭션으로 맡는다. 주문 행을 잠근 뒤 그 트랜잭션에서 처음으로 결제를 읽고, 시도가 잠근 주문의 것인지 `Payment.belongsTo(orderId)`로 본다. 아니면 `IllegalStateException`이고 다시 판정하지 않는다(ADR-L9). 그다음 `ApprovalAcceptance`의 답으로 `succeed`와 주문의 `completePayment`(결제 전 → 결제 완료), 또는 `reject`를 부르고, 그 답 `ApprovalDecision`을 돌려준다. `completeOtherAndFail`은 상대 시도에 대한 답과 이 시도를 바꿨는지를 함께 돌려주고, 완료면 상대 시도의 주문을 결제 완료로 바꾼다. 번호에 맞는 시도가 없으면 상대 답은 변경 없음이다. `reject`는 REJECTED로 바꿨으면 돌려줄 금액만큼의 환불을 만들어 돌려주고, 같은 메서드가 그 환불을 저장한다. 다른 tx 서비스를 부르지 않고 리포지토리와 도메인 메서드를 직접 다룬다(`docs/conventions/optimistic-lock.md` '두 tx 단위작업을 한 tx로 묶을 때'). 환불은 보내지 않는다(`data-model.md` '받아들일 수 있는 승인 판정').

## 다시 확인 흐름

`ResolveLookupUseCase`가 승인 요청 안의 다시 확인과 대사 배치의 다시 확인을 함께 맡는다.

1. 보내기 직전의 시각을 읽고, 결제 키로 토스를 조회한다(트랜잭션 밖). 승인 요청 안에서는 조회 직전에 서킷 허락을 따로 받는다. 허락하지 않으면 조회하지 않고 확인 중으로 둔다.
2. 답을 `PgLookupAnswer`로 옮긴다.
3. 시도를 다시 읽는다.
4. `PgLookupVerdict`가 시도와 답으로 할 일(`PgLookupAction`)을 정하고, 그 일을 각자의 트랜잭션에서 낙관 락으로 커밋한다. 경합에 지면(승인 요청 흐름의 정의와 같다) 3부터 다시 한다. 이긴 쪽이 시도를 끝냈으면 다시 판정이 '아무것도 하지 않음'으로 끝난다. 다시 하는 실패와 횟수, 못 끝냈을 때 확인 중으로 두는 것은 ADR-L9를 따른다. 대사는 다음 대사에 맡기고, 승인 요청은 승인 요청 흐름 10으로 간다(P-SCN-002, P-SCN-021).
5. 다른 결제 번호의 승인이 드러나면, 그 결제 번호로 시도를 찾아 승인 확정하는 것과 이 시도를 `failByRevealedOther(PgApproval)`로 FAILED(`PAYMENT_KEY_MISMATCH`)로 끝내는 것을 **한 트랜잭션**으로 커밋한다(`PaymentApprovalService.completeOtherAndFail(otherPaymentId, otherOrderId, paymentId, PgApproval)`, 번호에 맞는 시도가 없으면 상대 값은 비어 있다). 승인 답이 다른 결제 번호의 승인이었을 때도 같다. 그래서 중간에 멈추면 이 시도가 확인 중으로 남아 다음 대사가 같은 답으로 다시 넘긴다.
   - 상대 시도의 id와 orderId는 트랜잭션 전에 결제 번호로 따로 읽어 넘긴다. 트랜잭션 안에서는 상대 주문 행을 잠근 뒤 처음으로 상대 시도와 이 시도를 읽고, 상대 시도가 잠근 주문의 것인지 `complete`와 같이 본다. 둘 다 낙관 락으로 저장한다. 그래서 상대 시도가 그 사이 자기 승인 요청으로 끝났으면 그 상태를 읽어 '변경 없음'이 되고, 환불 접수는 많아야 한 번이다(P-SCN-016).
   - 그 시도는 결제 번호로만 찾는다. 요청한 회원으로 거르지 않고, 시도의 주인 기준으로 주문을 잠그고 환불을 접수한다. 요청자의 응답은 자기 시도만 다시 읽어 만든다. 결제사 승인이 실제로 있는 결제 번호를 반영하는 일이라 남의 시도에 대한 요청이 아니다.
   - 상대 시도의 결제 키는 상대 시도의 전이 메서드가 드러난 승인의 값으로 덮어쓴다. 이 시도의 결제 키는 이 시도가 보낸 값 그대로다(P-FR-004).
   - 번호에 맞는 시도가 없으면 이 시도를 FAILED(`PAYMENT_KEY_MISMATCH`)로 끝내며 드러난 결제 번호와 결제 키를 `closeDetail`에 남긴다. `completeOtherAndFail`이 이 시도를 바꿨다고 돌려줬을 때만 커밋 뒤 운영자에게 알려, 요청 안 다시 확인과 대사가 겹쳐도 알림은 많아야 한 번이다. 커밋과 알림 사이에 서버가 멈추면 알림은 빠지고 기록만 남는다. 결제 번호는 모두 이 서버가 만들므로 결제사가 틀린 답을 줄 때만 생기는 경우라 이를 받아들인다.

대사 배치(`ReconcilePaymentUseCase`)는 대상 고르기·회차·밀림 알림(대사 대상이 임계 개수를 넘으면 운영자에게 보내는 지연 알림)을 지금대로 두고, 이력 조회와 승인 재요청 대신 이 유스케이스를 부른다.

| 값 | 지금 값 | 하는 일 |
| --- | --- | --- |
| 대상 | UNKNOWN(유예 없음), 승인 요청 시각에서 유예가 지난 IN_PROGRESS | 서버가 승인 호출 전후에 멈춰 IN_PROGRESS로 남은 시도도 회수된다. UNKNOWN은 요청 안의 다시 확인과 겹칠 수 있지만 둘 다 조회라 결제사 상태를 바꾸지 않고, 확정은 낙관 락이 하나만 통과시킨다 |
| 유예 | 30초 (`payment.postprocess.reconcile.grace`) | 요청 안의 승인과 다시 확인을 합친 최대 대기(연결 3초+읽기 10초, 두 번이면 26초)보다 길어, 요청 흐름이 승인 답을 기다리는 IN_PROGRESS를 대사가 함께 집지 않는다 |
| 간격표 | 10초·30초·2분·5분·10분, 그 뒤 10분마다 계속 | 마지막 간격은 횟수 상한 없이 계속 집는다(`ReconcileSchedule`) |
| 주기 | 1분 | |

1시간 안 확정의 근거: 토스는 승인하지 않은 결제를 인증 뒤 약 33분에 `EXPIRED`로 바꿨고(`docs/payment-gateway/toss-sandbox.md`), 대사는 그 뒤 10분 안에 다시 조회한다. 이 근거는 결제사가 다시 확인에 답하는 동안, 그리고 가상계좌가 꺼져 있을 때만 선다. 가상계좌 승인 답(`WAITING_FOR_DEPOSIT`)은 입금 기한까지 끝나지 않기 때문이다. 가상계좌를 끄는 것은 '배포 때 할 일'에 있다. 어느 전제가 깨져도 결제 통지 배치가 승인 요청 시각부터 1시간이 넘은 확인 중 시도를 운영자에게 알린다. 지금의 통지 기준인 '만든 지 1시간'은 결제창을 연 채 오래 둔 정상 시도에도 알림을 내므로 승인 요청 시각으로 바꾼다.

---

## 결제 시작 흐름

판정 순서는 upstream `domain/payment.md`의 '요청을 받을 때'다.

1. `Idempotency-Key` 헤더(1~64자)나 본문이 계약의 입력 제약을 어기면 `INVALID_REQUEST`. `provider`가 `TOSSPAYMENTS`가 아니면 `PAYMENT_PG_NOT_SUPPORTED`.
2. 주문을 찾는다(회원 범위). 없으면 `ORDER_NOT_FOUND`.
3. `(회원, 결제 멱등 키)`로 시도를 찾는다. 있으면 주문이 같은지 보고(다르면 `PAYMENT_IDEMPOTENCY_KEY_CONFLICT`) 그 시도의 바깥에 보이는 상태를 돌려준다. 응답의 `amount`는 언제나 시도에 저장된 `amount`다.
4. `PaymentStartPolicy`가 주문이 결제 완료인지, 그 주문의 활성 시도, 주문이 결제할 수 없는지로 정한다. 주문이 결제 완료면 `ORDER_ALREADY_PAID`, 확인 중인 시도가 있으면 `PAYMENT_RESULT_PENDING`, 결제할 수 없으면 `ORDER_NOT_PAYABLE`, 그 밖이면 5로 간다.
5. 같은 주문의 READY 시도를 EXPIRED(`SUPERSEDED`)로 끝내고 새 시도를 만든다(한 트랜잭션). 활성 시도를 상태로 가르는 분기는 두지 않는다. 다시 읽은 앞 시도가 READY가 아니면 전이가 거부되고 6으로 간다.
6. 5가 경합에 지면('승인 요청 흐름'의 정의와 같다. 유일 제약 위반, 앞 시도의 낙관 락 충돌, 할 수 없는 전이) 1부터 다시 판정한다. 유일 제약 위반은 adapter가 도메인 예외로 바꾼다(ADR-L3). 트랜잭션 밖의 usecase가 트랜잭션 단위 작업을 통째로 다시 부르는 `docs/conventions/optimistic-lock.md` 'retry — skip과 같은 기준'의 retry다. 다 졌거나 다시 하지 않는 실패를 만나면 `INTERNAL_ERROR`다(ADR-L9). 진 요청은 이긴 쪽이 커밋한 상태로 다시 판정한 결과를 받는다. 예:
   - 같은 키가 이겼으면 3에서 이긴 시도를 받는다. 주문이 다르면 `PAYMENT_IDEMPOTENCY_KEY_CONFLICT`다.
   - 승인 요청이 이겨 앞 시도가 아직 확인 중이면 4에서 `PAYMENT_RESULT_PENDING`, 이미 완료면 `ORDER_ALREADY_PAID`, 이미 실패면 새 시도다.
   - 주문 만료가 이겼으면 4에서 `ORDER_NOT_PAYABLE`이다.
   - 다른 키의 결제 시작이 이겼으면 그 시도를 끝내고 새 시도를 만든다.

결제 시작은 주문 행을 잠그지 않는다. 그래서 주문 만료와 겹치면 취소된 주문에 READY 행이 남을 수 있고, 그대로 둔다(`data-model.md` '바깥에 보이는 상태', P-SCN-015).

## 결제 상태 조회 흐름

1. 경로의 결제 번호 형식이 다르면 `PAYMENT_NOT_FOUND`.
2. 결제 번호와 회원으로 시도를 찾는다. 없으면 `PAYMENT_NOT_FOUND`.
3. 주문을 읽어 바깥에 보이는 상태를 200으로 돌려준다. 결제사를 부르지 않는다.

## 주문 목록·상세의 결제 상태

`OrderQueryService`가 주문마다 `isUnpayable`을 구해 `OrderPaymentReader`에 넘기고, adapter가 마지막 시도의 `visibleState`로 결제 상태를 만든다. `visibleState`가 결제할 수 없는지를 보는 것은 마지막 시도가 READY일 때뿐이고, 그때는 그 행이 활성 시도라 확인 중인 시도가 없으므로 `hasPendingPayment`를 거짓으로 넘긴다. 결제 쪽을 따로 읽지 않는다. 이렇게 구한 `isUnpayable`은 `visibleState`에만 넘기고 다른 표시에 쓰지 않는다. 그래서 READY 행이 남은 취소된 주문도 주문 목록·상세에서 중단으로 보인다(P-SCN-015).

---

## 동시성 정리

| 겹치는 것 | 막는 것 | 진 쪽이 받는 것 |
| --- | --- | --- |
| 같은 시도에 승인 요청 둘 | `markInProgress`의 낙관 락 | 다시 판정한 결과. 이긴 쪽이 확인 중이면 200 PENDING |
| 승인 요청과 주문 만료 | `markInProgress`·`failBeforeCall`과 `tryExpire`의 낙관 락 | 승인 요청이 지면 `ORDER_NOT_PAYABLE` |
| 승인 요청과 새 결제 시작 | 같은 시도 행의 낙관 락 | 승인 요청이 지면 `PAYMENT_ATTEMPT_CLOSED`. 결제 시작이 지면 다시 판정한 결과(이긴 쪽이 확인 중이면 `PAYMENT_RESULT_PENDING`) |
| 승인 요청 안의 다시 확인과 대사 | 전이마다 낙관 락. 승인 확정은 주문 행 잠금 | 다시 읽어 끝났으면 그대로 둔다 |
| 다시 확인이 드러낸 다른 번호의 승인과 그 시도 자신의 승인 확정 | 상대 주문 행 잠금, 두 시도의 낙관 락 | 늦은 쪽이 끝난 상태를 읽어 '변경 없음'. 환불 접수는 많아야 한 번 |
| 같은 키의 결제 시작 둘 | `uk_payment_member_idempotency`, 앞 시도의 낙관 락 | 다시 판정해 이긴 쪽의 시도 |
| 다른 키의 결제 시작 둘(같은 주문) | `uk_payment_active_order_key`, 앞 시도의 낙관 락 | 다시 판정해 새 시도. 앞 시도는 SUPERSEDED |
| 승인 요청과 기존 주문 포기 | 포기가 같은 트랜잭션에서 그 주문의 READY 시도를 중단으로 끝내는 낙관 락. 포기는 F07이 이 제약대로 만든다 | 승인 요청이 지면 `ORDER_NOT_PAYABLE`. 포기가 지면 확인 중인 시도가 있어 포기가 거부된다 |
| 결제 시작과 주문 만료 | 막지 않는다 | 취소된 주문에 READY가 남는다. 경합한 결제 시작 자신은 READY를 받을 수 있고, 그 뒤의 응답과 조회에는 중단으로 보이며 승인 요청은 `ORDER_NOT_PAYABLE`이다 |

회원 결제 요청은 낙관 락 충돌을 409 `COMMON-409-1`로 내보내지 않는다. 위처럼 다시 판정해 계약의 코드로 답한다.

---

## 토스 HTTP 클라이언트

- 승인 연결 3초·읽기 10초(ADR-L1). 다시 확인은 회원 요청에서 같은 값, 배치에서 연결 3초·읽기 5초. 설정 키는 `payment.pg.toss.timeout.*`이다. 읽기 값 옆에는 "토스는 60초를 권하지만 요청 스레드를 지키려고 10초로 둔다. 답을 못 받은 승인은 결제 키로 다시 확인해 끝낸다"는 뜻의 주석을 문장으로 둔다.
- 저절로 다시 보내지 않는다. `JdkClientHttpRequestFactory`(`java.net.http.HttpClient`)를 쓴다. JDK `HttpURLConnection`은 끊긴 keep-alive 연결에서 POST를 한 번 다시 보낼 수 있어(`sun.net.http.retryPost`) 쓰지 않는다(P-SCN-003).
- 승인에 `Idempotency-Key: <결제 번호>`를 싣는다. 같은 요청이 두 번 닿아도 토스가 같은 답을 돌려준다(`docs/payment-gateway/toss-sandbox.md` '보낸 값에 따라').
- 시크릿 키는 `Authorization: Basic base64(<secret>:)`로만 쓴다. 요청 헤더와 응답 원본은 애플리케이션 로그에 쓰지 않는다. 어댑터가 예외를 로그에 남길 때는 throwable 원본 대신 예외 종류와 HTTP 상태만 남긴다. 응답 본문 조각이 예외 메시지와 stack trace에 실리기 때문이다. 로그 마스킹에는 `Basic <값>` 전체와 시크릿 키 원문(`test_sk_`·`live_sk_`로 시작하는 값)을 가리는 패턴을 더한다. 토스 설정 객체는 문자열로 찍어도 키가 나오지 않게 한다(P-SCN-004).
- 호출 기록에는 응답에서 허용한 필드만 남긴다: `status`, `orderId`, `paymentKey`, `totalAmount`, `balanceAmount`, `method`, `lastTransactionKey`, `approvedAt`, 에러 `code`·`message`, `failure.code`·`failure.message`. 본문을 읽지 못하면 HTTP 상태와 본문 길이만 남긴다. 응답이 없으면 `CONNECT_FAILURE`·`READ_TIMEOUT` 중 하나만 남긴다. 구매자 휴대폰 번호, 계좌번호, 예금주, 영수증 링크는 남지 않는다.

## 서킷

회원 요청의 승인 호출과 그 안의 다시 확인이 지금 서킷을 거친다. 값은 지금대로다: 최근 20번 호출을 보고, 10번부터 판단해, 50% 이상 실패면 30초 열고, 반열림에서 5번 시험한다(`PgCircuitBreakerProperties`). 실패로 세는 것은 위 표의 "서킷 실패"(429, 5xx, 연결 실패, 읽기 시간 초과)뿐이다. 승인 거절, 우리 요청·키 오류, 판단할 수 없는 4xx, 읽지 못한 200은 세지 않는다(P-FR-005, ADR-L5). 열린 서킷에 막힌 승인 요청은 시도를 바꾸지 않고 503이다. 막힌 다시 확인은 확인 중으로 둔다.

## 환불

- 승인 확정의 받아들이지 않음과 주문 취소는 환불을 READY로 접수만 한다.
- 환불을 보내는 코드와 배치, READY 뒤로 옮기는 전이를 지운다(ADR-L2). 환불 통지 배치는 접수 뒤 1시간이 넘은 READY도 알린다(P-FR-008).

## 오류 코드

- 공통 코드를 계약 이름으로 바꾼다: `INVALID_REQUEST`, `UNAUTHORIZED`, `FORBIDDEN`, `INTERNAL_ERROR`. 모든 API에 적용된다(P-FR-007). 서버 내부 원인이 갈리는 500 코드들은 응답에서 `INTERNAL_ERROR` 하나로 보이고 로그에서 갈린다. 락 대기 실패는 로그에서 다른 500과 반드시 구분되게 남긴다. 인증 필터가 막은 호출은 토큰이 만료·무효·없음이어도 `UNAUTHORIZED`다. 로그인·토큰 재발급 API 자체의 코드와 다른 도메인의 코드는 바꾸지 않는다.
- 결제 API가 내는 코드는 계약의 오류 표 이름 그대로다. 주문 쪽 이름(`ORDER_NOT_FOUND`, `ORDER_ALREADY_PAID`, `ORDER_NOT_PAYABLE`)도 결제 오류 코드로 둔다. 같은 이름이던 REJECTED 종결 코드는 `ORDER_NOT_INIT`로 바꿔 겹치지 않는다. 주문 API의 코드는 바꾸지 않는다.
- `DuplicatePaymentAttemptException`은 `RuntimeException`을 직접 상속하고 오류 코드를 갖지 않는다(ADR-L3).
- 계약에 없는 결제 오류 코드(`PAYMENT_REQUEST_IN_PROGRESS`, `PAYMENT_ORDER_EXPIRED`, `PAYMENT_APPROVAL_FAILED`, `PAYMENT_AMOUNT_MISMATCH`, `PAYMENT_KEY_MISMATCH`, `PAYMENT_DUPLICATE` 등)는 응답으로 나가지 않게 지운다. 응답 오류 코드(`PaymentErrorCode`)에서 지우는 것이고, 같은 이름의 종결 코드(`PaymentCloseCode`)는 `data-model.md` '종결 코드'대로 남는다.

## 배포 때 할 일

- 토스 상점관리자에서 카드·간편결제만 켜고 가상계좌를 끈다. 서버는 그 밖의 결제수단을 받아들이지 않지만(`METHOD_NOT_ALLOWED`) 결제창에 보이지 않게 하는 것은 상점 설정이다. 가상계좌가 켜져 있으면 확인 중이 1시간 안에 끝나지 않는다('다시 확인 흐름'). PR 본문 점검 항목에 올린다(F01-SCN-002).
- 시크릿 키·클라이언트 키를 환경 변수로 넣는다. 저장소의 예시 파일에는 이름만 둔다.
