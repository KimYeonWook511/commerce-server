# 데이터 모델: F02-v8-refund-admin-retry

환불(`Refund`)만 바뀐다. 결제(`Payment`)는 결제사 취소로 완료할 때 돌려준 금액을 올리는 지금 역할 그대로다.

## 용어

| 용어 | 뜻 |
| --- | --- |
| 운영자 환불 대상 | 상태 `MANUAL_REVIEW`. 운영자 환불을 처리하는 동안에도 이 상태다 |
| 운영자 환불 | 운영자가 운영자 환불 대상 하나를 골라, 서버가 토스에 확인하고 필요하면 취소를 보내게 하는 요청 |
| 까닭 | `reviewCode`. 운영자 환불 대상으로 남아 있는 까닭 하나. 마지막으로 정해진 것이다 |
| 운영자 환불 대상인 이유 | `NOT_COMPLETED`·`PG_REJECTED`. 까닭에서 정해진다 |
| 환불 거절 사유 | `rejectReason`. 이유가 `PG_REJECTED`일 때 토스 오류 응답의 `message` |
| 마지막 답의 뜻 | `pendingAnswer`. 마지막으로 보낸 토스 취소의 답의 뜻. 운영자 환불이 쓸 토스 멱등 키를 정한다 |
| 운영자 환불 시작 시각 | `retryStartedAt`. 운영자 환불이 이 환불을 집거나 보내기 직전 확인을 커밋한 때. 운영자 환불이 처리하지 않을 때는 비어 있다 |
| 서버가 보내지 않은 취소 | 토스 취소 내역에서 취소 사유가 `[RF-`로 시작하지 않는 항목. 상태는 보지 않는다 |
| 보낸 뒤 유예 | 보낸 요청이 아직 토스에 닿을 수 있는 가장 긴 시간(90초). 자동 환불의 대사와 운영자 환불의 새 키가 같은 값을 쓴다 |

## 상태

상태는 `READY`·`IN_PROGRESS`·`UNKNOWN`·`SUCCEEDED`·`MANUAL_REVIEW` 다섯 그대로다. 바뀌는 것은 `MANUAL_REVIEW`에서 나가는 길이다.

```
READY / IN_PROGRESS / UNKNOWN ──(토스 답·조회·1시간 넘기기)──▶ MANUAL_REVIEW
MANUAL_REVIEW ──(운영자 환불의 조회나 취소에서 이 환불의 결제사 취소 확인)──▶ SUCCEEDED
MANUAL_REVIEW ──(운영자 환불이 완료되지 않음)──▶ MANUAL_REVIEW (까닭·환불 거절 사유가 바뀌고, 보냈으면 마지막 답의 뜻도 바뀐다)
```

- `MANUAL_REVIEW`에서 나가는 길은 운영자 환불뿐이다. `MANUAL_REVIEW`인 환불의 완료는 운영자 환불 시작 시각이 있고 근거와 같을 때만 받는다.
- 발송 배치·환불 대사·1시간 넘기기는 `MANUAL_REVIEW`를 집지 않는다(지금 대상 조건 그대로).

## 까닭과 운영자 환불 대상인 이유

`RefundReviewCode.reason()`이 이유를 돌려준다. 이유는 컬럼으로 두지 않는다. 같은 값을 두 칸에 두면 어긋날 수 있고, 이미 넘어가 있던 행도 저장된 까닭에서 맞는 이유가 나온다.

| 까닭 | 언제 | 이유 |
| --- | --- | --- |
| `CANCEL_DEADLINE_EXPIRED` | 토스 `EXCEED_MAX_REFUND_DUE` | `PG_REJECTED` |
| `CANCEL_NOT_ALLOWED` | 토스 `NOT_ALLOWED_PARTIAL_REFUND`·`NOT_SUPPORTED_REFUND` | `PG_REJECTED` |
| `PG_REFUND_REJECTED` | 토스 `REFUND_REJECTED` | `PG_REJECTED` |
| `PG_CANCEL_AMOUNT_MISMATCH` | 이 환불 표시가 붙은 끝난 취소의 금액이 다르다 | `NOT_COMPLETED` |
| `UNSETTLED_TOO_LONG` | 열린 때부터 1시간 안에 완료되지 않았다 | `NOT_COMPLETED` |
| `REFUNDABLE_AMOUNT_EXCEEDED` | 이미 취소됐다거나 잔액이 모자란다는 답 뒤 조회에 이 환불의 취소가 없다 | `NOT_COMPLETED` |
| `PG_LOOKUP_UNANSWERED` (새) | 운영자 환불의 조회가 답을 받지 못했다(인증 실패 포함) | `NOT_COMPLETED` |
| `PG_CANCEL_NOT_DONE` (새) | 운영자 환불의 조회에 이 환불 표시가 붙은 끝나지 않은 취소가 있다 | `NOT_COMPLETED` |
| `FOREIGN_CANCEL_EXISTS` (새) | 운영자 환불의 조회에 서버가 보내지 않은 취소가 있다 | `NOT_COMPLETED` |
| `PG_CANCEL_UNDETERMINED` (새) | 운영자 환불로 보낸 취소의 결과를 모른다 | `NOT_COMPLETED` |
| `RESEND_TOO_SOON` (새) | 새 키로 보내야 하는데 마지막으로 보낸 지 보낸 뒤 유예가 안 지났다 | `NOT_COMPLETED` |

- 까닭은 운영자 환불 대상으로 갈 때와 운영자 환불이 완료되지 않을 때마다 덮어쓴다. 완료돼도 지우지 않는다.
- 환불 거절 사유는 까닭을 정하는 관문 하나(`toManualReview(까닭, 상세, 토스 message)`)가 정한다. 이유가 `PG_REJECTED`이고 토스가 `message`를 줬을 때만 그 값(255자에서 자른다)이고, 그 밖에는 비운다. 운영자 환불 대상으로 가거나 머무는 전이는 모두 이 관문을 거친다.
- 이유와 환불 거절 사유는 `MANUAL_REVIEW`일 때만 보인다. `Refund.reviewReason()`·`rejectReason()`은 그 밖의 상태면 null을 돌려준다.
- 검토 상세(`reviewDetail`)는 지금처럼 토스 `code`를 남긴다.

## 마지막 답의 뜻

`pendingAnswer`는 지금까지 결과를 모르는 동안에만 값이 있었다. 이제 운영자 환불 대상으로 넘어간 뒤에도 남겨, 운영자 환불이 쓸 키를 정한다. 규칙은 하나다. **마지막으로 보낸 토스 취소의 답의 뜻을 남기고, 보내지 않은 전이는 바꾸지 않는다.**

| 전이 | 남기는 값 |
| --- | --- |
| 1시간 넘기기 | `IN_PROGRESS`면 `NO_ANSWER`(답을 기다리던 중이었다), 그 밖에는 그대로 |
| 조회로 넘김(`reviewByLookup`) | 그대로 |
| 취소될 수 없다는 답으로 넘김 | `REJECTED` |
| 금액이 다른 표시 취소의 답으로 넘김 | `ANSWER_MISMATCH` |
| 운영자 환불이 보내지 않고 끝남 | 그대로 |
| 운영자 환불이 보내기 직전 확인 | `NO_ANSWER` |
| 운영자 환불이 보낸 취소의 답 | 아래 '운영자 환불이 받은 답' 표 |

운영자 환불이 보낼 키(`Refund.retrySendKey(now, policy)`):

| 조건 | 키 |
| --- | --- |
| 보낸 적이 없다(`lastRequestedAt`이 비어 있다) | 같은 키 |
| 마지막 답의 뜻이 `REJECTED`·`CLAIMED_CANCELED`이고 마지막으로 보낸 지 보낸 뒤 유예가 지났다 | 시도 번호를 올린 새 키 |
| 마지막 답의 뜻이 `REJECTED`·`CLAIMED_CANCELED`이고 보낸 뒤 유예가 안 지났다 | 보내지 않는다(`RESEND_TOO_SOON`) |
| 그 밖(`NO_ANSWER`·`IN_FLIGHT`·`ANSWER_MISMATCH`·비어 있음) | 같은 키 |

- 보낸 뒤 유예는 보내기 직전 확인을 커밋한 뒤 멈춘 운영자 환불이 늦게 옛 키로 보낼 수 있는 동안 새 키를 쓰지 않게 한다. 같은 키 둘은 토스가 한 번만 처리하지만, 다른 키 둘은 둘 다 성립할 수 있다.
- 토스가 문서에 있는 오류 코드로 답했는데 그 답을 잃은 채(`NO_ANSWER`) 1시간에 넘어간 환불은, 회복 뒤 첫 운영자 환불이 같은 키로 보내 토스가 저장해 둔 오류만 받는다. 돈은 나가지 않고, 그 답이 `REJECTED`로 남아 보낸 뒤 유예가 지난 다음 운영자 환불이 새 키로 보내 완료된다. 55분 동안 자동 재전송의 답을 모두 잃어야 생긴다. F02-FR-016이 허용하는 결과다.

## 운영자 환불이 받은 답

| 토스 답(`PgCancelAnswer`) | 결과 | 까닭 | 환불 거절 사유 | 마지막 답의 뜻 |
| --- | --- | --- | --- | --- |
| 성립(`SUCCEEDED`) | `SUCCEEDED` | 그대로 | (보이지 않는다) | 비운다 |
| 취소될 수 없음(`NOT_CANCELABLE`) | `MANUAL_REVIEW` | 그 답의 까닭 | 토스 `message` | `REJECTED` |
| 금액 다름(`AMOUNT_MISMATCH`) | `MANUAL_REVIEW` | `PG_CANCEL_AMOUNT_MISMATCH` | 비운다 | `ANSWER_MISMATCH` |
| 판단할 수 없음(`UNDETERMINED`) | `MANUAL_REVIEW` | `PG_CANCEL_UNDETERMINED` | 비운다 | 그 답의 뜻(`NO_ANSWER`·`IN_FLIGHT`·`REJECTED`·`CLAIMED_CANCELED`) |

## 운영자 환불의 전이

모든 전이는 `Refund`의 이름 있는 메서드이고 낙관 락(`version`)으로 저장한다. 근거(`RefundBasis`)에 운영자 환불 시작 시각을 더한다. 운영자 환불 밖의 흐름에서는 늘 비어 있어 지금 대조가 그대로다. 시각은 컬럼 정밀도(마이크로초)로 잘라 저장한다.

| 전이 | 받는 조건 | 하는 일 | 돌려주는 것 |
| --- | --- | --- | --- |
| `claimRetry(now, policy)` | 없음 | `SUCCEEDED`이거나 `READY`·`IN_PROGRESS`·`UNKNOWN`이면 바꾸지 않는다. `MANUAL_REVIEW`이고 운영자 환불 시작 시각이 비었거나 1분이 지났으면 그 시각을 `now`로 둔다 | `RetryClaim`: `CLAIMED`(근거), `ALREADY_SUCCEEDED`, `NOT_RETRYABLE`, `BUSY` |
| `prepareRetrySend(basis, now, policy)` | 근거가 지금 행과 같다 | `retrySendKey`로 키를 정한다. 새 키면 시도 번호를 올린다. 마지막으로 보낸 시각과 운영자 환불 시작 시각을 `now`로, 마지막 답의 뜻을 `NO_ANSWER`로 둔다. 보내지 않는 경우면 아무것도 바꾸지 않는다 | 바뀐 근거, 또는 보내지 않음(`RESEND_TOO_SOON`) |
| `settleRetryWithoutSend(basis, 까닭)` | 근거가 지금 행과 같다 | 관문으로 까닭을 바꾸고 운영자 환불 시작 시각을 비운다. 마지막 답의 뜻은 그대로다 | 바꿨는지 |
| `settleRetryAnswer(basis, 답, 토스 code, 토스 message)` | 근거가 지금 행과 같다 | 위 '운영자 환불이 받은 답' 표대로 바꾸고 운영자 환불 시작 시각을 비운다 | 바꿨는지 |
| `releaseRetry(basis)` | 근거가 지금 행과 같다 | 운영자 환불 시작 시각만 비운다. 토스를 부르지 못하고 끝날 때 쓴다 | 바꿨는지 |
| `Payment.confirmRefundByPg(…, MANUAL_REVIEW)` | 근거가 지금 행과 같고 운영자 환불 시작 시각이 있다 | `SUCCEEDED`로 하고 운영자 환불 시작 시각과 마지막 답의 뜻을 비운다 | `RefundConfirmation` |

- 보낸 뒤의 전이는 `prepareRetrySend`가 돌려준 근거로 대조한다.
- 1분과 보낸 뒤 유예는 `RefundPostProcessPolicy`가 갖는다.

## 이 환불의 결제사 취소와 서버가 보내지 않은 취소

- 이 환불의 결제사 취소를 가르는 규칙은 그대로다. 사유가 `[<환불 키>-`로 시작하고 `DONE`이며 금액이 환불 금액과 같은 항목이다.
- 운영자 환불은 조회한 잔액을 토스 취소 요청의 잔액 확인 값(`refundableAmount`)으로 싣는다. 조회한 뒤 보내기 전에 그 결제에 어떤 취소든 생기면 토스는 취소하지 않고 거절하고, 그 답은 '운영자 환불이 받은 답'의 판단할 수 없음(`CLAIMED_CANCELED`)이다. 다음 운영자 환불은 조회한 그 취소가 서버가 보내지 않은 취소면 보내지 않고(`FOREIGN_CANCEL_EXISTS`), 같은 결제의 다른 환불을 서버가 보낸 취소면 '마지막 답의 뜻'의 키 표대로 하되, 보낸 뒤 유예(90초)가 지나면 새 키와 새 잔액으로 보낸다.
- 서버가 보낸 취소인지는 도메인 함수 `Refund.isSentByServer(cancelReason)`가 환불 키 형식으로 판단한다. 토스 어댑터와 테스트용 결제사(`FakePaymentGateway`)가 이 함수로 취소 내역을 가려, 조회 결과(`PgRefundLookup`)에 서버가 보내지 않은 취소가 있는지를 싣는다.

## 완료 알림

`needsCompletionNotice()`는 토스에서 두 번 취소된 채 완료된 환불만 고른다. 운영자 환불 대상을 거쳤다는 이유로는 고르지 않는다.
