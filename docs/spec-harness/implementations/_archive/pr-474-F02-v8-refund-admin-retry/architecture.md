# 구조: F02-v8-refund-admin-retry

모두 `payment` 모듈 안에서 바뀐다. 레이어 배치는 `docs/conventions/package-structure.md`를 따른다.

## 더하는 것

| 레이어 | 클래스 | 하는 일 |
| --- | --- | --- |
| presentation | `AdminRefundController` | `GET /admin/refunds`, `POST /admin/refunds/{refundId}/retry`. `@RequireRole(Role.ROLE_ADMIN)`. 환불 번호·페이지 번호가 1 이상의 정수가 아니면 `INVALID_REQUEST` |
| usecase | `GetReviewRefundsUseCase` | 운영자 환불 대상 목록 한 쪽(20개)과 전체 수 |
| usecase | `RetryRefundUseCase` | 운영자 환불 흐름. 트랜잭션을 열지 않는다 |
| domain | `RefundReviewReason` | `NOT_COMPLETED`·`PG_REJECTED` |
| domain | `RetryClaim` | 운영자 환불 집기의 결과(`CLAIMED`·`ALREADY_SUCCEEDED`·`NOT_RETRYABLE`·`BUSY`) |
| domain/repository | `ReviewRefundRow` | 목록 한 줄. 환불 번호, 주문 번호, 결제 번호, 환불 금액, 열린 때, 까닭, 환불 거절 사유 |
| domain/policy | `RefundRecheckPolicy`에 운영자 환불 판정 | 조회 결과와 취소 답으로 운영자 환불의 다음 행동을 정한다 |

`RefundService`에 운영자 환불 전이(집기, 보내기 직전 확인, 완료되지 않음 반영, 놓기, 완료)를 더한다. 전이의 규칙은 `data-model.md`의 '운영자 환불의 전이'에 있다. 결제사 취소로 완료하는 것은 지금처럼 `confirm`이 `Payment.confirmRefundByPg`를 부른다.

## 운영자 환불의 흐름

```
RetryRefundUseCase.retry(refundId)
 1. RefundService.claimRetry            ─ 커밋. 환불 없음→404. RetryClaim이
                                           ALREADY_SUCCEEDED→SUCCEEDED, NOT_RETRYABLE→409, BUSY→지금 상태
 2. PaymentGatewayPort.findRefundCancel ─ 토스 조회 (ADMIN_REQUEST)
 3. RefundRecheckPolicy.decideOnRetryLookup
      이 환불의 취소 있음      → RefundService.confirmRetry → SUCCEEDED
      조회 실패·인증 실패      → settleRetryWithoutSend(PG_LOOKUP_UNANSWERED)
      금액 다름                → settleRetryWithoutSend(PG_CANCEL_AMOUNT_MISMATCH)
      끝나지 않은 표시 취소    → settleRetryWithoutSend(PG_CANCEL_NOT_DONE)
      서버가 보내지 않은 취소  → settleRetryWithoutSend(FOREIGN_CANCEL_EXISTS)
      없음                     → 4로
 4. RefundService.prepareRetrySend      ─ 커밋. 키는 Refund가 정한다.
                                           보낸 뒤 유예 전이라 새 키를 못 쓰면 settleRetryWithoutSend(RESEND_TOO_SOON)
 5. PgCallLogService.startRefundCall    ─ 실패하면 releaseRetry 후 지금 상태 (토스를 부르지 않는다)
 6. PaymentGatewayPort.cancel            ─ 토스 취소 (ADMIN_REQUEST). 흐름 2단계가 읽은 잔액을 잔액 확인 값으로 싣는다
 7. 답이 성립이면 confirmRetry → SUCCEEDED, 아니면 settleRetryAnswer
                                         ─ 4가 돌려준 근거로 대조한다
 8. 환불을 다시 읽어 상태·이유·환불 거절 사유를 돌려준다
```

- 1·4가 알린 시각 기록처럼 운영자 환불이 아닌 쓰기와의 낙관 락 경합에 지면 `ContentionRetry`로 그 전이를 새로 읽은 행으로 다시 한다(`optimistic-lock.md`의 결제사를 부르기 직전의 전이).
  - 1은 아직 자기 집기가 없으니 `claimRetry`를 그대로 다시 한다. 이때의 `BUSY`는 다른 운영자 환불의 집기다.
  - 4는 1이 돌려준 근거로 `prepareRetrySend`를 다시 한다. 알린 시각은 근거에 없어 근거가 그대로면 이어 가고, 근거가 달라졌으면(다른 운영자 환불이 1분 뒤 집었다) 토스를 부르지 않고 지금 상태를 돌려준다.
  - 끝내 지면 자기 집기를 놓고(`releaseRetry`) 지금 상태를 돌려준다.
- 4가 근거 대조에 지면(1분이 지나 다른 운영자 환불이 집었다) 토스를 부르지 않고 지금 상태를 돌려준다.
- 3·7의 반영이 경합에 지면 `ContentionRetry`로 다시 하고, 끝내 지면 반영하지 않는다. 자기 집기를 놓을 수 있으면 놓고 200으로 지금 상태와 마지막 이유를 돌려준다. 반영하지 못한 토스 성립은 다음 운영자 환불의 조회가 완료로 잡는다.
- 인증 실패와 통과는 `PgAuthFailureAlert`에 알린다.
- 예상하지 못한 예외는 공통 처리로 `GlobalExceptionHandler`가 `INTERNAL_ERROR`로 답한다. 운영자 환불 시작 시각이 남아 있어도 1분 뒤에는 새 요청이 집을 수 있다.

## 토스 호출

- `PgCallSource`에 `ADMIN_REQUEST`를 더한다. 운영자가 화면에서 기다리므로 회원 요청과 같은 제한 시간(연결 3초, 읽기 10초)을 쓴다.
- 승인 서킷(`PgCallGuard`)을 거치지 않는다. 운영자 환불은 운영자가 토스가 돌아왔는지 확인하며 누르는 요청이라, 서킷이 막으면 그 확인을 할 수 없다.
- `PgCancelResult`에 토스 `message`를 더한다. `PgRefundLookup`에 서버가 보내지 않은 취소가 있는지를 더한다. `TossCancelClassifier`가 `Refund.isSentByServer`로 채우고, 실제 토스 사유로 같은 판정이 나오는지는 그 단위 테스트가 본다.
- `PgCancelRequest`에 잔액 확인 값(없으면 비움)을 더한다. 운영자 환불만 흐름 2단계에서 조회한 잔액을 싣고, `TossClient`는 값이 있을 때만 `refundableAmount`로 보낸다. 자동 흐름은 지금처럼 싣지 않는다. 조회한 뒤 보내기 전에 다른 취소가 생기면 토스는 취소하지 않고 `NOT_MATCHES_REFUNDABLE_AMOUNT`로 답하고, 이 코드는 `TossCancelClassifier`의 지금 분류에서 이미 취소됐을 수 있다는 답(`CLAIMED_CANCELED`)이다.
- 테스트용 `FakePaymentGateway`도 조회 결과에 서버가 보내지 않은 취소를 같은 함수로 싣는다. 사유가 `[RF-`로 시작하지 않는 취소를 넣어 상점관리자 직접 취소를 흉내 낸다. 같은 키면 잔액을 보기 전에 처음 답을 그대로 돌려주고, 새 키에서 잔액 확인 값이 지금 잔액과 다르면 취소하지 않고 `NOT_MATCHES_REFUNDABLE_AMOUNT`로 답한다. 조회와 취소 사이에 취소를 끼워 넣는 길을 둔다.
- 자동 흐름(`SendRefundUseCase`의 답 반영)도 토스 `message`를 넘기고, 환불 거절 사유는 `Refund`의 관문이 정한다.

## 지우는 것

- `RecheckReviewedRefundUseCase`, `RefundBatchScheduler.recheck`
- `RefundService.claimForRecheck`·`applyRecheck`, `Refund.claimForRecheck`
- `RefundRepository.findRecheckTargets`와 JPA 쿼리
- `RefundPostProcessPolicy`의 `RECHECK_INTERVAL`·`recheckBasedBefore`·`isRecheckDue`
- `Refund.toManualReview`가 마지막 답의 뜻을 지우는 줄
- `RefundRecheckPolicy.decideOnLookup`의 `MANUAL_REVIEW` 갈래

## 알림

- `NotifyRefundUseCase`의 운영자 환불 대상 문구: 관리자 화면에서 운영자 환불하라는 안내, 환불 번호, 이유, 환불 거절 사유. 사람이 돌려줘야 한다는 말과 상점관리자를 먼저 확인하라는 말은 뺀다.
- `NotificationPort.notifyRefundCompleted`에서 까닭을 빼고, 두 번 취소된 환불만 알린다.
- 다시 알리는 간격(1시간)은 그대로다.
