# Architecture: F02-v6-payment-refund

> 구조·책임·데이터 흐름. 상태·답 분류·시간 규칙은 `data-model.md`, 스키마는 `db-schema.md`.

---

## 바뀌는 것 한눈에

| 자리 | 바뀌는 것 |
| --- | --- |
| `payment/application/port/PaymentGatewayPort` | `cancel`과 `findRefundCancel`을 더한다 |
| `payment/infrastructure/pg/toss/` | 취소 호출, `cancels[]` 읽기, 취소 답 분류표(`TossCancelClassifier`), 취소 응답의 호출 기록 허용 필드 |
| `payment/domain/Refund` | 회원 번호·시도 번호·보류한 답·마지막 요청 시각·완료 알림 시각·이중 취소 표시, 생성 검사, 근거와 시각 경계를 대조하는 전이 메서드 |
| `payment/domain/Payment` | `confirmRefundByPg(refund, 결제사 취소 목록, 근거)`, `openRefund`가 회원 번호를 받는다 |
| `payment/domain/` | 새로. 취소 답의 뜻 `PgCancelAnswer`, 조회 결과 `PgRefundLookup`, `RefundReviewCode`의 값 정리 |
| `payment/domain/policy/RefundPostProcessPolicy` | 시간 규칙(발송 틈·보낸 뒤 유예·간격표·보내기 멈춤·넘기는 때·넘긴 뒤 조회 간격·인증 실패 재알림)의 기준 시각과 밀림 판정(밀림 기준·재알림 간격)을 맡는다. 밀림 기준은 결제 대사와 같은 설정 키를 `application/config/`가 읽어 넘긴다 |
| `payment/domain/policy/RefundRecheckPolicy` | 새로. 취소 답의 뜻·조회 결과·`pendingAnswer`·보내기 멈춤으로 다음 행동을 정한다 |
| `payment/application/usecase/SendRefundUseCase` | 새로. 환불 하나를 집어 토스로 보내고 답을 반영한다 |
| `payment/application/usecase/DispatchRefundUseCase` | 새로. 발송 배치와 그 밀림 알림 |
| `payment/application/usecase/ReconcileRefundUseCase` | 새로. 환불 대사와 그 밀림 알림 |
| `payment/application/usecase/HandOverOverdueRefundUseCase` | 새로. 1시간 넘기기 |
| `payment/application/usecase/RecheckReviewedRefundUseCase` | 새로. 넘긴 뒤 조회 |
| `payment/application/usecase/NotifyRefundUseCase` | 대상을 `MANUAL_REVIEW`와 완료 알림이 남은 환불로 바꾸고, 보내기 직전에 상태를 다시 읽으며, 문구에 환불 키·까닭(`reviewCode`)·상점관리자 확인 안내를 싣는다 |
| `payment/application/port/NotificationPort`, `payment/infrastructure/notification/SlackNotificationAdapter` | 완료 알림과 인증 실패 알림 메서드를 더한다 |
| `payment/application/service/RefundService` | 집기·답 반영·성립 반영·완료 알림 기록 트랜잭션. 성립 반영은 `Payment.confirmRefundByPg`로 결제 행도 갱신한다 |
| `payment/application/support/PgAuthFailureAlert` | 새로. 인증 실패 알림과 1시간 간격 |
| `payment/infrastructure/persistence/RefundRepositoryAdapter` | `uk_refund_member_idempotency` 위반도 `DuplicateRefundRequestException`으로 바꾼다 |
| `payment/domain/exception/DuplicateRefundRequestException` | `RuntimeException`을 직접 상속한다. 언제나 잡혀 다시 판정되므로 응답 코드를 갖지 않는다 |
| `common/.../ContentionRetry` | `payment/application/support/`에서 옮긴다. "경합에 졌다"의 판정과 다 졌을 때 던질 예외는 부르는 흐름이 넘긴다 |
| `payment/presentation/scheduler/` | 환불 전용 스레드 풀, 1시간 넘기기 전용 스레드, 네 배치의 진입점 |
| `order/application/usecase/CancelOrderUseCase` | Redis 선점을 없애고 다시 판정, 접수 뒤 바로 보낸다 |
| `order/application/service/CancelPaidOrderService` | 회원 단위 취소 멱등 키 조회, 계약 순서의 판정 |
| `order/domain/` | 취소 요청 대조가 "품목을 골랐는지"를 본다, `Order.planCancellation`이 취소 줄 검사를 모두 한다(`data-model.md` '취소 요청을 받을 때'), 오류 코드를 계약 이름으로 |
| `order/infrastructure/cache/RedisOrderIdempotencyStore` | 취소 선점 메서드를 지운다 |

---

## 결제사 port

```
PgCancelResult cancel(PgCancelRequest request, PgCallSource source)
PgRefundLookupResult findRefundCancel(String pgPaymentKey, String refundKey, long refundAmount, PgCallSource source)
```

- `PgCancelRequest`: 결제 키, 환불 키, 토스 멱등 키, 사유, 환불 금액. 전액 취소여도 금액을 싣는다.
- `PgCancelResult`: 답의 뜻(`PgCancelAnswer`), 토스 코드(기록·알림용 문자열, 분기에 쓰지 않는다), 인증 실패인가, 서킷이 실패로 셀 답인가, 호출 기록 값(승인의 `callRecord()`와 같다). 결제사 취소 항목은 `PgRefundCancel`(`data-model.md` 'Aggregate')이다. `PgCancelAnswer`는 `payment/domain`의 타입으로 성립(이 환불의 결제사 취소 목록)·취소될 수 없음(까닭)·금액이 다름·판단할 수 없음(`pendingAnswer`)이다.
- `PgRefundLookupResult`: 조회 결과(`PgRefundLookup`), 토스 코드(기록·알림용 문자열), 인증 실패인가, 서킷이 실패로 셀 답인가. `PgRefundLookup`은 `payment/domain`의 타입으로 갈래(이 환불의 결제사 취소 있음·표시가 붙은 취소의 금액이 다름·표시가 붙은 취소가 `DONE`이 아님·없음·답 없음), 있으면 이 환불의 결제사 취소 목록, 결제 잔액이다.
- port DTO는 도메인 타입을 싣기만 해 `RefundRecheckPolicy`가 application에 기대지 않는다.
- `cancelReason` 만들기와 "이 환불의 결제사 취소" 가르기(`data-model.md` 같은 이름의 절)는 토스 필드에 매인 일이라 어댑터 안에서 끝난다. 부르는 쪽은 환불 키와 금액만 넘기고, 어댑터는 `cancelReason` 문자열 없이 `PgRefundCancel`의 값을 돌려준다.
- 취소 호출은 호출 기록(`tbl_pg_call_log`, `REFUND`)에 남긴다. 남기는 법과 허용 필드는 ADR-L13이 정한다. 어댑터는 결과에 기록 값을 싣기만 하고, 기록 행을 만들고 결과를 채우는 일은 `SendRefundUseCase`가 `PgCallLogService`로 한다(아래 흐름의 2·4).
- 읽기 제한 시간: 회원 요청 10초, 환불 배치의 취소·조회 65초, 연결 3초(ADR-L12). 결제 대사의 5초는 그대로다.

---

## 환불 하나를 보내는 흐름 (`SendRefundUseCase`)

```
1. 집기   RefundService.claimForSend  (tx)  집을 때 본 상태·시도 번호·대사 횟수가 그대로이고
          지금 시각에 열린 지 55분이 안 됐을 때만(전이 메서드가 본다)
          READY·UNKNOWN → IN_PROGRESS, 새 키면 attemptSeq+1, lastRequestedAt
          낙관 락에 지거나 값이 바뀌었으면 부르지 않고 끝낸다
2. 부르기  PgCallLogService로 호출 기록 행을 만든 뒤 PaymentGatewayPort.cancel (tx 밖)
          기록 행을 만들지 못하면 부르지 않는다. 환불은 IN_PROGRESS로 남아 대사가 맡는다
3. 반영   RefundService.applyCancelAnswer (tx)  그 답을 받은 시도 번호·집을 때의 lastRequestedAt이
          지금 행과 같고 IN_PROGRESS일 때만
          RefundRecheckPolicy가 정한 전이를 한다. 성립이면 Payment.confirmRefundByPg로
          낙관 락에 지면 이 usecase가 tx 밖에서 3번 단계(반영)를 새로 불러 세 번까지, 못 하면 IN_PROGRESS로 둔다
          90초 뒤 대사가 조회로 정한다
4. 기록   반영 뒤에 호출 기록에 결과를 채운다. 실패하면 ERROR 로그만 남기고 반영은 그대로다
```

- 같은 키로 보낼지 새 키로 보낼지는 부르는 쪽이 `RefundRecheckPolicy`의 출력을 넘긴다. 이 흐름은 스스로 고르지 않는다.
- 회원 요청 흐름에서는 1 앞에 승인 서킷의 허락을 받는다. 허락이 없으면 환불은 `READY`로 남는다. 허락은 흐름이 어떻게 끝나든 돌려준다.
- 배치는 서킷을 거치지 않는다(루트 ADR "결제사 호출의 출처는 부른 쪽이 넘기고, 회원 요청에서 부른 호출만 서킷을 거친다").

---

## 회원 취소 흐름 (`CancelOrderUseCase`)

```
1. Idempotency-Key 1~64자 검사 → INVALID_REQUEST
2. ContentionRetry.run: CancelPaidOrderService.cancelPaidOrder (tx)
     주문 행을 회원 번호 조건으로 잠근다 → 없으면 ORDER_NOT_FOUND
     (회원 번호, 취소 멱등 키)로 회원 환불을 찾는다
       다른 주문의 환불 → CANCEL_IDEMPOTENCY_KEY_CONFLICT
       이 주문의 환불, 다른 품목·수량 → CANCEL_IDEMPOTENCY_KEY_CONFLICT
       이 주문의 환불, 같은 요청 → 그 결과(replay)
     주문이 결제 완료가 아님 → ORDER_NOT_CANCELLABLE
     품목 검사 → CANCEL_ITEMS_INVALID / CANCEL_QUANTITY_EXCEEDED
     환불 열기(회원 번호 포함) · 결제 저장 · 취소 내역(품목을 골랐는지 포함) · 재고 복구
     (결제를 환불보다 먼저 저장해야 결제 행 충돌이 환불 저장의 flush에 섞이지 않고 결제 행 경합으로 드러난다)
   다시 판정하는 경우: DuplicateRefundRequestException, 결제 행 낙관 락 충돌. 세 번 다 지면 INTERNAL_ERROR
3. replay가 아니면 SendRefundUseCase.sendNow(refundId, MEMBER_REQUEST)
4. 환불·주문·결제를 다시 읽어 응답. 환불 상태는 PENDING·SUCCEEDED
```

- 3에서 무슨 일이 나도 응답은 받아들인 취소의 결과다. 보내기가 예외로 끝나면 ERROR 로그(stack, `refundId`·`orderId`)를 남기고 환불은 그 상태로 배치가 맡는다.
- 다른 주문의 환불인지는 환불의 결제를 읽어 그 주문 번호로 가린다.
- 결제 완료 주문에 확인 중인 결제가 함께 걸린 경우(지금의 `ORDER_REFUND_NOT_AVAILABLE`)는 지금도 생기지 않는 조합이라 계약 코드 대신 `INTERNAL_ERROR`로 둔다.

---

## 배치

토스를 부르는 세 배치(발송·대사·넘긴 뒤 조회)는 환불 전용 스레드 풀(`refundTaskScheduler`, 2개)에서, 1시간 넘기기는 전용 스레드 하나(`refundHandOverScheduler`)에서 돈다. 네 배치 모두 앞 차례가 끝난 뒤 10초 쉬고 다시 돈다(fixed delay). 환불 전용 풀과 전용 스레드는 결제 통지·환불 통지가 쓰는 후처리 풀, 결제 대사 풀과 따로 돈다. 토스가 답하지 않아 발송·대사가 환불 풀을 몇 시간 잡아도 1시간 넘기기는 제 주기에 돈다. 대상을 고르는 경계는 모두 `RefundPostProcessPolicy`에서 받는다. 네 배치 모두 건마다 집기와 처리를 격리해, 한 건이 예외로 끝나면 에러 로그를 남기고 다음 건으로 간다. 그 차례의 나머지를 멈추는 것은 인증 실패뿐이다.

한 차례에 집는 환불 수는 자르지 않는다. 자른다고 총 처리 시간이 줄지 않고, 1시간 약속은 따로 도는 1시간 넘기기와 집는 순간의 55분 확인이 지킨다. 대신 발송 배치와 환불 대사는 한 차례 대상 수가 밀림 기준을 넘었다고 `RefundPostProcessPolicy`가 판정하면 `NotificationPort.notifyReconcileBacklog`로 알린다('알림'). 결제의 `PaymentPostProcessPolicy`는 부르지 않는다.

### 발송 배치 (`DispatchRefundUseCase`)

- 대상: 열린 지 10초가 지났고 55분이 안 된 `READY`. 10초는 회원 요청 흐름이 먼저 집게 두는 틈이다. 받아들이지 않음 결제 시도의 환불도 여기서 처음 나간다.
- 건마다 `SendRefundUseCase.send(refundId, BATCH, 같은 키)`.

### 환불 대사 (`ReconcileRefundUseCase`)

- 대상: 간격표가 된 `UNKNOWN`과 보낸 지 90초가 지난 `IN_PROGRESS`. 둘 다 열린 지 1시간이 안 된 것. 열린 지 55분이 지났으면 조회만 하고 보내지 않는다.
- 건마다 대사 횟수를 올려 따로 커밋해 집는다. 보낸 지 90초가 지난 `IN_PROGRESS`는 이 집기에서 `UNKNOWN`(`NO_ANSWER`)으로 바뀐다(`data-model.md` '상태 전이'). 조회한 뒤 `RefundRecheckPolicy`가 정한 대로 하고, 그 전이는 집기의 값과 대조한다(`data-model.md` '조회로 정하기', '근거가 낡았으면 바꾸지 않는다'). 다시 보내야 하면 `SendRefundUseCase` 흐름의 1~3을 거친다.

### 1시간 넘기기 (`HandOverOverdueRefundUseCase`)

- 대상: 열린 지 1시간이 된 `READY`·`IN_PROGRESS`·`UNKNOWN`.
- 토스를 부르지 않는다. 고를 때 본 값과 대조하고, 전이 메서드가 지금 시각으로 1시간을 다시 본 뒤 `MANUAL_REVIEW`(`UNSETTLED_TOO_LONG`)로 바꾼다. DB만 쓰고 자기 스레드에서 돌아, 늦어도 열린 때부터 1시간 + 한 주기 안에 넘긴다.
- 넘기기 뒤에 온 옛 취소 답은 환불이 `IN_PROGRESS`가 아니라서 반영하지 않는다. 그 취소가 성립했으면 넘긴 뒤 조회가 찾는다.

### 넘긴 뒤 조회 (`RecheckReviewedRefundUseCase`)

- 대상: 토스에 보낸 적 있는 `MANUAL_REVIEW` 중 기준 시각(`lastReconcileAt`, 없으면 `lastRequestedAt`)에서 10분이 지난 것.
- 건마다 대사 횟수를 올려 따로 커밋해 집고 조회한다(`data-model.md` '넘긴 뒤 조회'). 이 환불의 결제사 취소가 있으면 집기의 값과 대조해 `Payment.confirmRefundByPg`로 `SUCCEEDED`로 바꾼다.
- 완료 알림은 이 배치가 아니라 환불 통지가 보낸다(아래 '알림').

### 인증 실패

- 인증 실패는 401 `UNAUTHORIZED_KEY`와 400 `INVALID_API_KEY`다.
- 토스를 부르는 세 배치(발송·대사·넘긴 뒤 조회)는 취소나 조회가 인증 실패를 받으면 그 차례의 나머지를 부르지 않는다.
- 1시간 넘기기는 토스를 부르지 않아 인증 실패와 상관없이 넘긴다. 기능 spec이 1시간 안에 완료되지 않은 환불을 예외 없이 넘기라고 한다(F02-FR-008).
- `PgAuthFailureAlert`가 운영자에게 알린다. 인스턴스 안에서 마지막으로 알린 시각을 들고 이어지는 동안 1시간마다 다시 알린다. 토스 호출이 한 번 인증을 통과하면 이어짐이 끝난다. 회원 요청 흐름의 인증 실패도 같은 알림을 부른다.

---

## 토스에 동시에 나가는 호출

| 부르는 곳 | 많아야 |
| --- | --- |
| 결제 대사 | 1 (결제 대사 풀) |
| 환불 발송·대사·넘긴 뒤 조회 | 2 (환불 전용 풀) |
| 회원 요청 흐름(승인·취소) | 요청 스레드 수. 승인 서킷이 장애 때 막는다 |

배치만으로는 동시에 3개다(환불 발송이 통지 풀을 굶기던 문제, #334).

---

## 알림

| 알림 | 보내는 곳 | 언제 | 실패하면 |
| --- | --- | --- | --- |
| 사람이 처리 | 환불 통지(`NotifyRefundUseCase`, 10분마다) | `MANUAL_REVIEW`가 된 뒤 다음 차례에 처음, 이어지는 동안 1시간마다 | 통지 시각을 남기지 않아 다음 차례에 다시 보낸다. 지금 동작 그대로다 |
| 완료 | 환불 통지 | 넘긴 뒤 조회로 완료됐거나 결제사 취소가 둘 이상인 환불. 고르는 조건은 `data-model.md` '넘긴 뒤 조회' | `completionNotifyAt`을 남기지 않아 다음 차례에 다시 보낸다 |
| 밀림 | 발송 배치·환불 대사 | 한 차례 대상 수가 밀림 기준을 넘을 때. 배치마다 1시간에 한 번 | 에러 로그. 그 차례는 끝까지 돈다 |
| 인증 실패 | `PgAuthFailureAlert` | 인증 실패를 받았을 때, 이어지는 동안 1시간마다 | 에러 로그. 다음 인증 실패 때 다시 보낸다 |

- 환불 통지의 대상은 `MANUAL_REVIEW`와 완료 알림이 남은 환불이다. 지금의 "열린 지 1시간이 지난 `READY`·`IN_PROGRESS`·`UNKNOWN`" 줄은 없앤다. 1시간 넘기기가 늦어도 한 주기 안에 넘기므로 그 줄로 알릴 환불이 없고, 남겨 두면 넘기기 직전에 안내 없는 알림이 먼저 나가 사람이 처리 알림이 1시간 밀린다.
- 한 차례에 집는 수(100건)는 그대로 두고, 완료 알림이 남은 환불을 먼저, 그다음 알린 적 없는 `MANUAL_REVIEW`, 그다음 마지막으로 알린 시각이 이른 순(같으면 식별자 순)으로 집는다. 다시 알리는 `MANUAL_REVIEW`가 100건 넘게 쌓여도 새로 넘어간 환불과 완료 알림이 밀리지 않게 하기 위해서다(#451).
- 환불 통지는 대상을 고른 뒤 보내기 직전에 그 환불의 상태를 다시 읽고, 고를 때와 달라졌으면 보내지 않는다. 넘긴 뒤 조회가 그사이 완료로 바꾼 환불에 "돌려줘야 한다"가 늦게 나가지 않게 한다.
- 사람이 처리 알림에는 "돌려주기 전에 토스 상점관리자에서 그 결제의 취소 내역을 확인하라"를 싣는다.
- 완료 알림은 두 사실을 따로 보고 해당하는 안내를 모두 싣는다. `reviewCode`가 있으면(사람이 처리를 거침) "결제사 취소가 확인돼 완료됐다. 직접 돌려주지 말고, 이미 돌려줬으면 구매자에게서 돌려받아야 한다"를, `pgDuplicateCancel`이 켜졌으면 "결제사에서 두 번 취소됐다. 구매자에게서 한 번 몫을 돌려받아야 한다"를 싣는다. 둘 다면 운영자가 직접 돌려준 몫과 결제사의 한 번 몫을 함께 돌려받아야 한다.
- 새 알림은 주문 번호, 결제 번호, 환불 키, 까닭(`reviewCode`), 위 안내를 싣는다. 인증 실패 알림은 토스 코드와 처음 받은 시각을 싣는다. 회원 번호, 결제 키, 시크릿 키, 토스 응답 원본은 싣지 않는다.
- 새 알림은 Slack의 `manual-review` webhook으로 보낸다. 설정 키를 더하지 않는다.

---

## 동시성 정리

| 겹치는 것 | 막는 것 | 진 쪽 |
| --- | --- | --- |
| 같은 취소 멱등 키의 취소 둘 | `(회원 번호, 취소 멱등 키)` 유일 제약 | 다시 판정해 이긴 쪽의 환불로 replay |
| 한 주문의 부분취소 둘 | 주문 행 비관 락, 결제 행 낙관 락 | 다시 판정해 남은 수량으로 받거나 거부 |
| 회원 흐름과 배치가 같은 환불을 보냄 | 집기의 값 대조와 환불 행 낙관 락 | 부르지 않고 물러난다 |
| 두 서버의 대사가 같은 환불을 집음, 한쪽이 조회 뒤 멈췄다 깨어남 | 집기의 값 대조(상태·시도 번호·대사 횟수) | 부르지 않고 물러난다 |
| 늦게 온 옛 시도의 답과 새 시도 | 답 반영의 시도 번호·`lastRequestedAt` 대조. 같은 키로 다시 집어도 `lastRequestedAt`이 바뀐다 | 반영하지 않는다 |
| 고른 뒤 늦게 집음 | 집기 전이가 지금 시각으로 55분을 본다 | 집지 않는다 |
| 대사와 1시간 넘기기 | 1시간 경계를 한 policy에서 받고, 두 쪽 전이가 지금 시각으로 경계를 본다. 넘기기는 고를 때 본 값과도 대조한다 | 바꾸지 않는다 |
| 넘기기와 늦게 온 취소 답 | 답 반영은 `IN_PROGRESS`일 때만 | 반영하지 않는다. 성립했으면 넘긴 뒤 조회가 찾는다 |
| 두 서버의 넘긴 뒤 조회 | 집기의 값 대조 | 부르지 않고 물러난다 |
| 사람이 처리 알림과 넘긴 뒤 조회의 완료 | 환불 통지가 보내기 직전에 상태를 다시 읽는다 | 보내지 않는다 |
| 성립 반영과 다른 취소의 결제 행 갱신 | 결제 행 낙관 락 | 다시 읽어 3번까지 |
| 같은 결제의 두 환불이 토스에 동시에 감 | 토스가 뒤의 것을 `ALREADY_REFUNDING_PAYMENT`로 거절 | `REJECTED`로 두고 다음 차례에 조회 뒤 새 키 |

---

## 오류 코드

| 지금 | 바뀐 뒤 |
| --- | --- |
| `ORDER_NOT_FOUND`(`ORDER-404`) | 코드 문자열을 `ORDER_NOT_FOUND`로. 주문 상세·결제 시작 문서가 이미 이 이름이다 |
| `ORDER_CANCEL_NOT_ALLOWED`(`ORDER-409-2`) | 취소 API에서 `ORDER_NOT_CANCELLABLE`(409) |
| `REFUND_IDEMPOTENCY_KEY_CONFLICT`(`PAYMENT-400-23`) | 취소 흐름에서 `CANCEL_IDEMPOTENCY_KEY_CONFLICT`(409) |
| 그 주문에 없는 품목·수량 1 미만의 `INVALID_REQUEST`, 같은 품목 두 줄 | `CANCEL_ITEMS_INVALID`(400). 품목 번호가 양의 정수가 아니면 계약대로 `INVALID_REQUEST`에 남는다 |
| `ORDER_CANCEL_QUANTITY_EXCEEDED`(`ORDER-409-9`) | `CANCEL_QUANTITY_EXCEEDED`(409) |
| `ORDER_CANCEL_IN_PROGRESS`, 결제 행 경합의 `OPTIMISTIC_LOCK_CONFLICT` | 없앤다. 다시 판정 |
| `DuplicateRefundRequestException`의 409 `PAYMENT-409-22` | 없앤다. 응답 코드를 갖지 않는 예외가 된다 |

`DuplicateRefundRequestException`을 잡는 곳은 회원 취소의 다시 판정(`ContentionRetry`) 하나다. 시스템 환불 저장(`PaymentApprovalService`의 받아들이지 않음)은 결제 행 낙관 락을 먼저 통과한 트랜잭션만 하고, `Payment.reject`가 이미 받아들이지 않음이면 환불을 만들지 않아 이 위반이 나지 않는다. 나면 결함이라 잡지 않고 그 흐름의 기존 실패 처리(요청이면 안전망 500, 결제 대사면 에러 로그 뒤 다음 주기)로 간다.

`GlobalExceptionHandler`·`CommonErrorCode`는 바꾸지 않는다. 낙관 락 충돌의 409 처리는 다른 API를 위해 그대로 두고, 취소 흐름은 그 전에 잡아 다시 판정한다.

---

## 배포 때 할 일

- 취소 응답의 환불 상태 이름이 계약대로 바뀐다(`COMPLETED`·`IN_PROGRESS` → `SUCCEEDED`·`PENDING`). 웹이 받는 값이 바뀌므로 F02-v6 계약을 따르는 웹과 함께 배포한다. 루트 ADR "주문 조회는 결제·환불 상태를 웹과 합의한 이름으로 내보낸다"의 Consequences다.
- V19는 컬럼과 제약만 더하고, 운영 DB에 환불 행이 없어 데이터 작업은 없다. V19를 적용하기 직전에 `tbl_refund`에 회원 환불 행이 없는지 다시 확인한다. 있으면 회원 번호가 비어 같은 키 재요청이 이전 결과를 받지 못한다.
