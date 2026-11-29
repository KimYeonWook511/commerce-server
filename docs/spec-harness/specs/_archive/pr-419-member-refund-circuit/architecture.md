# Architecture: member-refund-circuit

> `plan.md`의 구조 결정을 구체화한다. 이번 작업에서 바뀌는 흐름만 적는다.

---

## 바뀌는 곳

| 레이어 | 파일 | 바뀌는 것 |
| --- | --- | --- |
| application usecase | `ExecuteRefundUseCase` | 출처가 회원 요청이면 진행 중 전이 전과 환불 이력 조회 전에 서킷 허락을 받고, 결과를 알리거나 반납한다 |
| application usecase | `ClosePaymentUseCase` | 반려 두 메서드가 출처를 받아 환불 실행에 넘긴다 |
| application usecase | `ConfirmApprovalUseCase` | `confirmApproved`·`confirmFromHistory`가 출처를 받아 반려에 넘긴다 |
| application usecase | `RequestApprovalUseCase` | 승인 확정에 `MEMBER_REQUEST`를 넘긴다 |
| application usecase | `ReconcilePaymentUseCase` | 승인 확정에 `BATCH`를 넘긴다 |
| application port dto | `PgRefundResult` | `gatewayFault`가 더해진다 |
| infrastructure | `GatewayAdapter` | 환불 결과에 `gatewayFault`를 싣는다 |

바뀌지 않는 곳: `CancelOrderUseCase`(지금도 `send`가 돌려준 상태를 응답 값으로 접는다. `READY`는 "처리 중"이다), `DispatchRefundUseCase`·`ReconcileRefundUseCase`(`BATCH`), `PgCallGuard`·`PgCallPermit`·`CircuitBreakerPgCallGuard`, 서킷 설정, 도메인(`Refund`·`Payment`), 스키마, API.

---

## 환불 실행의 허락 흐름

`ExecuteRefundUseCase.send(payment, refund, source)`:

1. 환불이 `READY`가 아니면 지금처럼 부르지 않고 현재 상태를 돌려준다. 허락을 받지 않는다(SCN-010).
2. 시도 번호가 0이 아니면 지금처럼 이력으로 그 시도가 없음을 확인한다. 회원 흐름이 보내는 환불은 접수 상태라 시도 번호가 0이어서 이 갈래에 오지 않는다(`spec.md` Aggregate 경계의 불변식). 그래서 이 이력 조회에는 서킷을 두지 않는다.
3. 출처로 허락을 받는다.
   - `MEMBER_REQUEST`: `PgCallGuard.tryAcquire()`. 빈 값이면 INFO를 남기고 결제사를 부르지 않은 채 `READY`를 돌려준다(SCN-001·002·009·015). 진행 중 전이도 호출 기록도 없다.
   - `BATCH`: 허락을 받지 않는다. 서킷을 보지도 세지도 않는다(SCN-004·005). 아래 5·6의 결과 알림과 반납은 허락이 있을 때만 한다. 아무것도 하지 않는 `PgCallPermit` 구현을 만들지 않는다 — application에 두면 port와 구현이 같은 레이어에 놓이고, infrastructure에 두면 서킷 port 모양이 바뀐다.
4. 허락을 쥔 채 지금 흐름을 그대로 탄다. 진행 중 전이 → 호출 기록 → 결제사 호출 → 결과 반영.
5. 결제사 어댑터의 결과 값을 받는 즉시 `permit.complete(result.gatewayFault())`로 알린다. 결과 반영(DB 전이)보다 앞이다. 결과 반영이 실패해도 결제사가 답한 사실은 이미 서킷에 들어간다.
6. 메서드를 나가는 `finally`에서 `permit.release()`를 부른다. 결과를 알린 허락에는 아무 일도 일어나지 않고, 결과 없이 나온 허락만 반납된다(SCN-011·012). 반납되는 경우는 진행 중 전이에서 질 때, 호출 기록 저장이 실패할 때, 결제사 호출 전이나 호출 중 예외다.

`resend`(환불 대사의 같은 키 재전송)는 `BATCH`로만 불리므로 허락을 받지 않는다.

### 환불 이력 조회(환불 가능 금액 초과 거절 뒤)

`settleAgainstHistory`가 결제사 이력을 읽기 직전에 같은 방식으로 허락을 하나 더 받는다(FR-007).

- 환불 호출의 허락은 5에서 이미 결과를 알렸으므로 이 허락은 새 것이다. 반열림이면 시험 호출 자리를 하나 더 쓴다.
- `MEMBER_REQUEST`에서 빈 값이면 INFO를 남기고 이력을 읽지 않은 채 환불 상태를 그대로 둔다. 지금 이력 조회가 실패할 때와 같다(`IN_PROGRESS`, SCN-013). 환불 대사가 유예 시간 뒤 이력을 읽어 확정한다.
- 이력 결과를 받으면 `permit.complete(history.gatewayFault())`로 알리고(SCN-014), `finally`에서 반납한다.

### 로그

| 때 | 레벨 | 담는 것 |
| --- | --- | --- |
| 환불 호출 전 서킷 거절 | INFO, stack 없음 | `refundId`, `paymentId`. 발송 배치에 맡긴다는 문장 |
| 환불 이력 조회 전 서킷 거절 | INFO, stack 없음 | `refundId`, `paymentId`. 환불 대사가 확정한다는 문장 |

결제사 장애는 서킷 열림 WARN 한 줄이 알린다. 거절은 장애 동안 요청마다 같은 원인으로 반복되므로 WARN으로 쌓지 않고, 환불 식별자로 찾을 수 있게 INFO로 남긴다. PR#410 승인 흐름의 이력 조회 서킷 거절(`RequestApprovalUseCase.leaveUnknown`)과 같다.

서킷 상태 전환 로그(열림 WARN, 반열림·닫힘 INFO)는 PR#410 그대로다.

---

## 승인 반려의 출처 전달

```
RequestApprovalUseCase ──MEMBER_REQUEST──▶ ConfirmApprovalUseCase.confirmApproved / confirmFromHistory
ReconcilePaymentUseCase ─────BATCH───────▶          │
                                                    ▼
                                ClosePaymentUseCase.rejectAmountMismatch / rejectOrderNotPayable
                                                    │ source
                                                    ▼
                                ExecuteRefundUseCase.send(payment, refund, source)
```

- `closeKeyMismatch`는 환불을 만들지 않아 출처를 받지 않는다.
- 회원 승인 요청의 승인 서킷 허락은 `RequestApprovalUseCase`가 결제사 승인 결과를 받은 직후 이미 결과를 알렸다. 그래서 그 뒤 반려가 받는 허락은 새 것이다. 승인이 결제사로 나간 사이 서킷이 열렸으면 반려 환불은 거절되어 `READY`로 남는다(SCN-002).

---

## 어댑터의 환불 결제사 실패 판정

`GatewayAdapter.refund`가 결과를 만들 때 `gatewayFault`를 정한다. 기준은 승인·이력 조회와 같은 `gatewayFault(exchange)`다.

| 응답 | 결과 | `gatewayFault` |
| --- | --- | --- |
| 연결 실패 | `retryableFailure(answered=false)` | true |
| 응답 없음(읽기 제한 시간 초과), 응답을 읽다 실패 | `unanswered` | true |
| 5xx, 429 | 갈래는 지금과 같다 | true |
| 2xx인데 본문이 없거나 결과 코드를 못 읽음 | `unanswered` | true |
| 401, 403, 그 밖의 4xx, 3xx(본문 유무 무관) | 갈래는 지금과 같다 | false |
| 결과 코드를 읽음(성공, 거절, 409 본문의 이전 응답, 모르는 코드) | `succeeded`·`unsettled`·`retryableFailure(answered=true)`·`terminalFailure` | false |

- 생성 함수: `succeeded`·`unsettled`·`terminalFailure`는 false로 고정한다. `unanswered`·`retryableFailure`는 어댑터가 넘긴다. `retryableFailure`는 결과 코드를 읽은 경우(점검 중 등)와 연결 실패·5xx가 한 갈래에 섞이기 때문이다.
- 환불 상태를 정하는 갈래(`outcome`·`answered`·`reviewCode`)는 바뀌지 않는다. `gatewayFault`는 서킷에만 쓰고 저장하지 않는다.

---

## 테스트 배치

| 시나리오 | 어디서 |
| --- | --- |
| SCN-001·002·003·008·009·010·012·013·014·015 | 서킷을 실제로 쓰는 Application 통합 테스트. 결제사 port만 mock으로 두고, 서킷은 테스트마다 초기화한다. 주문 취소는 `CancelOrderUseCase`, 승인 반려는 `RequestApprovalUseCase`에서 시작한다 |
| SCN-004·005 | 발송 배치(`DispatchRefundUseCase`)와 결제 대사(`ReconcilePaymentUseCase`)의 Application 통합 테스트. 서킷을 연 채 돌려 결제사 port가 `BATCH`로 불리고 서킷 결과 수가 그대로인지 본다 |
| SCN-006·007 | `GatewayAdapterTest`. 응답별 `gatewayFault`와 기존 갈래가 그대로인지 본다 |
| SCN-011 | 격리 동시성 테스트(`concurrency` 태그). 회원 흐름과 발송 배치를 동시에 돌려 결제사 취소 호출 수와 서킷 상태를 본다 |

---

## 부하 측정 구성

새 시나리오 `order-cancel-pg-outage`를 `load-test/scenarios/`에 둔다. PR#410의 `payment-pg-outage`와 같은 구간·속도·장애 스위치를 쓰고 취소 흐름을 더한다.

- **준비**: k6 `setup()`이 결제 완료 주문 약 3,600건을 실제 결제 흐름(장바구니 담기 → 주문 → 결제 시작 → 승인)으로 만든다. 가짜 결제사가 결제를 메모리에 기억해야 취소를 받으므로 DB 시드로 넣지 않는다. 요청은 묶어 보내 준비 시간을 줄인다.
- **흐름**: `payment-pg-outage`의 흐름 초당 20과 상품 목록 조회 초당 200에, 장애 구간 동안 준비한 주문을 초당 20건 취소하는 scenario를 더한다. 취소는 주문 하나에 한 번이다.
- **장애 스위치**: 승인과 취소를 함께 켜고 끈다(가짜 결제사 `POST /__fault`의 `APPROVE`·`CANCEL`). 켜기·끄기 응답이 200이 아니면 k6를 실패로 끝낸다.
- **측정 도구 변경**: 가짜 결제사에 실행된 취소를 시도 키와 함께 내주는 조회를 더한다. 환불 대조·대기 판정은 `load-test/fake-pg/`의 Python 모듈로 두고 unittest로 확인한다. 공용 `verify.sh`에 환불 대조를 더하는데, 취소가 없는 기존 시나리오에서는 0건으로 통과해 지난 측정과 비교가 깨지지 않게 한다. 두 시나리오가 함께 쓸 k6 코드가 생기면 `lib/`로 옮기고, `payment-pg-outage`의 동작은 바꾸지 않는다.
- **측정 뒤 확인**: 부하가 끝나면 `READY`·`IN_PROGRESS`·`UNKNOWN` 환불이 0건이 될 때까지 DB를 보며 기다리고, 걸린 시간을 남긴다(SCN-018). 정해 둔 상한 안에 0건이 되지 않거나, 0건이 된 뒤 `MANUAL_REVIEW` 환불이 1건이라도 있으면 실패로 끝낸다. 측정 뒤 완료의 정의는 "모든 환불이 `SUCCEEDED`"다. 대조(`verify.sh`)가 끝난 뒤 이 정의를 한 번 더 확인한다. 대조가 결제 정리를 기다리는 사이 결제 대사가 반려 환불을 새로 만들 수 있어서다.
- **환불 대조**: 가짜 결제사의 취소 기록과 DB의 환불을 비교한다. 한 환불에 취소가 두 번 실행된 건, 우리 쪽 `SUCCEEDED`인데 결제사에 취소가 없는 건, 결제사에 취소가 있는데 우리 쪽이 `SUCCEEDED`가 아닌 건을 센다(SCN-019). 결제 대조는 PR#410의 것을 그대로 돌린다.
- **고치기 전·뒤**: 고치기 전 jar는 이 브랜치가 갈라진 develop 커밋으로, 고친 jar는 이 브랜치로 만들어 `load-test/run.sh order-cancel-pg-outage --jar before=… --jar after=…`로 번갈아 잰다. 결과는 `load-test/results/`의 문서 하나에 적는다.
