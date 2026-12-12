# Data Model: F02-v6-payment-refund

> 도메인 계층이다. 물리 스키마는 `db-schema.md`가 다룬다. 식별·금액은 가져온 `upstream/contract.md`의 '식별'·'금액'을, 약속은 가져온 요구를 따른다. 환불의 상태와 전이, 결제사 답을 나누는 법, 1시간이 되기 전에 넘길 때는 기능 spec이 이 서버에 맡겨(가져온 `spec.md` 작성 규칙 '상태는 약속으로', 가져온 인터뷰 '구현 저장소에 맡김') 여기서 정한다.

---

## 용어집

가져온 `upstream/glossary.md`의 이름을 그대로 쓴다. 이 서버에서 더하는 이름만 적는다.

| 용어 | 코드 이름 | 뜻 |
| --- | --- | --- |
| 환불 키 | `refundKey` | 환불 하나에 서버가 붙인 값. `RF-` + 32자 |
| 시도 번호 | `attemptSeq` | 이 환불로 토스에 새 토스 멱등 키를 낸 횟수. 0부터 |
| 토스 멱등 키 | `pgIdempotencyKey` | `<환불 키>-<시도 번호>`. 토스 취소의 `Idempotency-Key` |
| 보류한 답 | `pendingAnswer` | `UNKNOWN`이 된 까닭인 토스 답의 뜻. 다음 차례에 무엇을 할지는 '조회로 정하기'가 이 값으로 정한다 |
| 이 환불의 표시 | — | `cancelReason`이 `[<환불 키>-`로 시작한다는 것. 금액·상태와 상관없이 이 환불로 보낸 취소임을 뜻한다 |
| 이 환불의 결제사 취소 | — | 아래 '이 환불의 결제사 취소' 절. 정본은 그 절 하나다 |
| 차례 | — | 배치 한 번의 실행. "그 차례의 나머지"는 같은 실행에서 아직 부르지 않은 환불이다 |
| 대사 횟수 | `reconcileCount` | 환불 대사나 넘긴 뒤 조회가 이 환불을 집은 횟수. 간격표의 몇 번째 간격을 쓸지 정한다 |
| 집기 | — | 토스를 부르기 전에 환불 행을 바꿔 따로 커밋하는 것. 다른 서버가 같은 환불을 부르지 않게 한다 |
| 1시간 넘기기 | `HandOverOverdueRefundUseCase` | 열린 지 1시간이 되도록 완료되지 않은 환불을 토스를 부르지 않고 `MANUAL_REVIEW`로 넘기는 배치. 다른 환불 배치와 떨어진 스레드 하나에서 돈다 |
| 넘긴 뒤 조회 | `RecheckReviewedRefundUseCase` | `MANUAL_REVIEW` 환불 중 토스에 취소를 보낸 적 있는 것을 조회해, 이 환불의 결제사 취소가 있으면 완료로 하는 배치 |
| 보내기 멈춤 | `RefundPostProcessPolicy` | 열린 지 55분이 지난 환불로는 새 취소를 보내지 않는 것 |
| 발송 배치 | `DispatchRefundUseCase` | `READY` 환불을 토스로 보낸다 |
| 환불 대사 | `ReconcileRefundUseCase` | `IN_PROGRESS`·`UNKNOWN` 환불을 조회해 정한다 |

이 서버는 결제사 답을 이렇게 나눈다. 코드와의 대응은 '토스 답 나누기'가 정본이다.

| 결제사 답 | 뜻 | 환불 |
| --- | --- | --- |
| 성립 | 취소 답이나 조회에 이 환불의 결제사 취소가 있다 | `SUCCEEDED` |
| 취소될 수 없음 | 취소 기한 지남·부분취소 불가·결제사 환불 거절 코드, 또는 토스가 처리하지 않았다고 답한 뒤 조회에 이 환불의 취소가 없고 다른 경로로 취소돼 잔액이 모자란다 | 바로 `MANUAL_REVIEW` |
| 금액이 다름 | 토스가 처리했다고 답했는데 이 환불의 표시가 붙은 `DONE` 취소의 금액이 환불 금액과 다르다. 기다려도 풀리지 않는다 | 바로 `MANUAL_REVIEW` |
| 판단할 수 없음 | 그 밖 | `UNKNOWN`이고 `pendingAnswer`에 토스 답의 뜻을 남긴다. 다음 차례에 '조회로 정하기'가 정한다 |

가져온 "환불 금액 합"은 `Payment.refundOpenedAmount`, 서버가 완료로 만든 환불 금액의 합은 `Payment.refundSucceededAmount`다.

---

## Aggregate

| Aggregate | 루트 | 안에 드는 것 | 이번에 바뀌는 것 |
| --- | --- | --- | --- |
| 결제 | `Payment` | — | 결제사 취소로 환불을 완료하고 돌려준 금액(`refundSucceededAmount`)을 올린다 |
| 환불 | `Refund` | — | 회원 번호, 시도 번호, 보류한 답, 마지막 요청 시각, 완료 알림 시각을 갖고 상태 전이를 한다 |
| 주문 | `Order` | `OrderItem`, `OrderItemCancellation` | 취소 내역이 "품목을 골랐는지"를 기억한다 |

- 결제사 호출 기록(`PgCallLog`)은 aggregate가 아니라 쌓기만 하는 기록이다.
- 세 aggregate는 서로 식별자로만 참조한다. 환불은 결제를 `paymentId`로, 취소 내역은 환불을 `refundId`로 가리킨다.
- 결제사 취소로 환불을 완료하는 길은 `Payment.confirmRefundByPg(refund, 결제사 취소 목록, 근거)` 하나다. 결제사 취소 항목은 `payment/domain`의 `PgRefundCancel`로, 어댑터가 `cancelReason`에서 읽은 환불 키, 취소 상태, 취소 금액, `transactionKey`, `canceledAt`을 싣는다. 이 메서드는 `cancelReason` 문자열을 보지 않고, 환불이 이 결제의 것이고 받을 수 있는 상태이며 근거('근거가 낡았으면 바꾸지 않는다')가 그대로인지, 항목마다 환불 키가 같고 `DONE`이고 금액이 같고 `transactionKey`가 있는지 본다. 이 메서드가 환불의 성립 전이(`Refund.confirmPgCancel`, 같은 패키지에서만 부른다)를 하고, 전이가 일어났을 때만 돌려준 금액을 올린다. 환불을 여는 길(`Payment.addRefund`)처럼 ArchUnit 규칙이 다른 곳에서 성립 전이를 부르지 못하게 막는다. 그래서 완료와 금액 반영이 따로 놀 수 없고, 환불 하나당 한 번만 반영된다.
- 반영한 뒤의 돌려준 금액이 환불 금액 합을 넘으면 금액은 올리지 않는다. 환불은 그래도 `SUCCEEDED`다(결제사에서 성립했으므로). 이 결과를 받은 서비스가 에러 로그를 남긴다.
- `refundSucceededAmount`는 결제사 취소로 완료된 환불 금액의 합이다. 운영자 완료 기록 작업(#438)은 다른 전이로 하고, 결제 행에 무엇을 남길지도 그 작업이 정한다.

---

## Refund 필드

| 필드 | 뜻 | 바뀌는 때 |
| --- | --- | --- |
| `memberId` | 회원 취소의 회원 번호. 시스템 환불은 비어 있다 | 열 때만 |
| `attemptSeq` | 시도 번호 | 조회로 이 환불의 취소가 없고 새 키로 보낼 때 1 오른다 |
| `pgIdempotencyKey` | `<환불 키>-<시도 번호>` | `attemptSeq`와 함께 |
| `lastRequestedAt` | 토스 취소를 마지막으로 보낸 시각 | `IN_PROGRESS`로 갈 때마다 |
| `reconcileCount`·`lastReconcileAt` | 대사 횟수와 마지막으로 대사나 넘긴 뒤 조회가 집은 시각. 이미 있는 필드다 | 대사나 넘긴 뒤 조회가 집을 때마다 |
| `pendingAnswer` | 보류한 답 | `UNKNOWN`으로 갈 때 채우고 다른 상태로 갈 때 비운다 |
| `pgTransactionId` | 이 환불의 결제사 취소의 `transactionKey` | 결제사 취소로 완료할 때 |
| `reviewCode`·`reviewDetail` | 사람이 처리로 간 까닭과, 토스 취소 답으로 갔을 때 그 토스 코드. 조회나 1시간 넘기기로 갔으면 `reviewDetail`은 비운다 | `MANUAL_REVIEW`로 갈 때. `SUCCEEDED`가 돼도 지우지 않는다 |
| `pgDuplicateCancel`·`pgDuplicateDetail` | 이 환불의 결제사 취소가 둘 이상이었는지와 그 모든 `transactionKey` | 결제사 취소 둘 이상을 보고 완료할 때 |
| `completionNotifyAt` | 완료 알림(아래 '넘긴 뒤 조회')을 보낸 시각 | 보내는 데 성공한 뒤 |

`MANUAL_REVIEW`인지는 `status`만 말한다. `reviewCode`는 사람이 처리로 간 까닭의 이력이라 `SUCCEEDED`에도 남는다.

`pendingAnswer` 값:

| 값 | 토스 답의 뜻 |
| --- | --- |
| `NO_ANSWER` | 답을 받지 못했거나 토스 본체의 답이 아니다. 연결 실패, 읽기 시간 초과, 본문을 못 읽음, 토스 오류 코드가 없는 5xx. 보낸 지 90초가 지나도 `IN_PROGRESS`인 것도 이것이다 |
| `IN_FLIGHT` | 같은 토스 멱등 키의 앞 요청이 처리 중이다 |
| `REJECTED` | 토스가 오류 코드를 실어 이 요청을 처리하지 않았다고 답했다 |
| `CLAIMED_CANCELED` | 토스가 이미 취소됐다거나 남은 금액이 모자란다고 답했다 |
| `ANSWER_MISMATCH` | 토스가 처리했다고 답했는데 이 환불의 표시가 붙은 취소가 없거나 `DONE`이 아니다 |

`reviewCode` 값:

| 값 | 언제 |
| --- | --- |
| `CANCEL_DEADLINE_EXPIRED` | 토스가 취소 기한이 지났다고 답했다 |
| `CANCEL_NOT_ALLOWED` | 토스가 이 결제는 취소·부분취소할 수 없다고 답했다 |
| `PG_REFUND_REJECTED` | 토스가 환불을 거절했으니 결제사에 문의하라고 답했다 |
| `REFUNDABLE_AMOUNT_EXCEEDED` | 조회에 이 환불의 취소가 없고 다른 경로로 취소돼 이 환불 금액을 더 취소할 수 없다. 돈은 이 환불로 나가지 않았다 |
| `PG_CANCEL_AMOUNT_MISMATCH` | 이 환불의 표시가 붙은 `DONE` 취소의 금액이 환불 금액과 다르다. 운영자가 토스 상점관리자와 대조해야 한다 |
| `UNSETTLED_TOO_LONG` | 열린 때부터 1시간 안에 완료되지 않았다 |

지금의 `REQUEST_REJECTED`와 `PAYMENT_AMOUNT_RECORD_BROKEN`은 없앤다. 서버가 고치면 받아들여질 거절은 사람이 처리로 가지 않고(ADR-L2), 결제 행의 금액 기록이 어긋나도 환불은 완료다(위 'Aggregate'). `REFUNDABLE_AMOUNT_EXCEEDED`는 이름을 두고 코드 주석을 위 뜻으로 고친다. `RefundReviewCode`·`RefundStatus`의 "값이 채워졌으면 사람이 처리 상태"라는 주석도 위 문단대로 고친다.

---

## 생성 불변식

| 지키는 것 | 자리 |
| --- | --- |
| 회원 취소 환불은 회원 번호가 있고, 시스템 환불은 비어 있다 | `Refund.open`이 요청자로 가른다 |
| 환불 키는 `RF-` + 32자다 | `Refund.open`이 검사한다. 식별이 키 길이가 같다는 데 기댄다 |
| 한 환불의 취소 내역 줄은 "품목을 골랐는지"가 모두 같다 | `OrderCancelPlan`이 값 하나를 들고 `Order.applyCancellation`이 모든 줄에 쓴다 |

---

## 시간 규칙

`RefundPostProcessPolicy`가 경계를 모두 계산한다. 배치는 받은 경계로 대상을 미리 거르고, 보내기 멈춤과 넘기는 때는 전이 메서드가 그 순간의 시각과 경계를 받아 다시 확인한다. 고른 뒤 늦게 집어도 경계를 넘지 않게 하기 위해서다. 단위 테스트로 경계를 본다.

| 규칙 | 값 | 쓰는 곳 |
| --- | --- | --- |
| 발송 틈 | 열린 지 10초가 지난 `READY`만 발송 배치가 집는다 | 발송 배치 |
| 보낸 뒤 유예 | 보낸 지 90초가 지난 `IN_PROGRESS`만 집는다. 90초는 배치 읽기 제한(65초)과 연결 제한(3초)의 합보다 길어야 한다 | 환불 대사 |
| 간격표 | `UNKNOWN`은 기준 시각 + 간격이 지나야 집는다. 간격은 대사 횟수 0·1·2·3·4 이상마다 10초·30초·2분·5분·10분이다. 기준 시각은 `lastReconcileAt`, 없으면 `lastRequestedAt`이다. 대사 횟수는 되돌리지 않는다 | 환불 대사 |
| 보내기 멈춤 | 열린 지 55분이 지난 환불로는 새 취소를 보내지 않는다. 집는 전이(`READY`·`UNKNOWN` → `IN_PROGRESS`)가 그 순간의 시각으로 보고 지났으면 집지 않는다. 발송 배치 대상에서 빠지고, 환불 대사는 조회만 한다. 55분에 배치 읽기 제한(65초)과 연결 제한(3초)을 더해도 1시간보다 짧아야 한다 | 회원 취소, 발송 배치, 환불 대사 |
| 넘기는 때 | 열린 지 1시간이 된 `READY`·`IN_PROGRESS`·`UNKNOWN`은 발송·대사 대상에서 빠지고 1시간 넘기기 대상이 된다. 세 쪽이 같은 경계 값을 쓰고, 넘기는 전이도 그 순간의 시각으로 1시간을 본다. 1시간 넘기기는 10초마다 돌아 늦어도 1시간 + 한 주기 안에 넘긴다 | 발송 배치, 환불 대사, 1시간 넘기기 |
| 넘긴 뒤 조회 간격 | 토스에 보낸 적 있는(`lastRequestedAt`이 있는) `MANUAL_REVIEW`는 기준 시각에서 10분이 지나면 집는다. 기준 시각은 `lastReconcileAt`, 없으면 `lastRequestedAt`이다 | 넘긴 뒤 조회 |
| 사람이 처리 알림 | 넘어간 뒤 다음 통지 차례(10분 안)에 처음 알리고, 이어지는 동안 1시간마다 다시 알린다. 지금 환불 통지 설정(`payment.postprocess.notify.interval`)을 그대로 쓴다 | 환불 통지 |
| 완료 알림 재전송 | 보내는 데 성공할 때까지 통지 차례(10분)마다 | 환불 통지 |
| 인증 실패 재알림 | 1시간 | `PgAuthFailureAlert` |
| 배치 주기 | 발송 배치·환불 대사·넘긴 뒤 조회·1시간 넘기기 모두 앞 차례가 끝난 뒤 10초(fixed delay) | 네 배치 |

---

## 상태

| 상태 | 계약의 환불 상태 | 뜻 |
| --- | --- | --- |
| `READY` | `PENDING` | 열렸고 토스에 아직 보내지 않았다 |
| `IN_PROGRESS` | `PENDING` | 토스에 보냈고 답을 기다린다 |
| `UNKNOWN` | `PENDING` | 토스 답이 판단할 수 없음이다. `pendingAnswer`에 그 뜻이 있다 |
| `SUCCEEDED` | `SUCCEEDED` | 이 환불의 결제사 취소가 성립했거나 운영자가 완료로 기록했다 |
| `MANUAL_REVIEW` | `PENDING` | 열린 지 1시간 안에 완료되지 않았거나 취소될 수 없어 사람이 처리한다. 새 취소를 보내지 않는다 |

## 상태 전이

모든 전이는 아래 표의 것뿐이다. 가져온 약속과 닿는 곳은 줄 끝에 적었다.

| 전이 | 서버 안의 조건 |
| --- | --- |
| — → `READY` | 회원 취소 접수, 또는 받아들이지 않음 결제 시도의 환불 접수 |
| `READY` → `IN_PROGRESS` | 열린 지 55분이 안 됐다. 보내기 직전에 따로 커밋한다. `lastRequestedAt`을 찍는다 |
| `UNKNOWN` → `IN_PROGRESS` | 열린 지 55분이 안 됐고, '조회로 정하기'가 같은 키나 새 키로 다시 보내라고 했다 |
| `IN_PROGRESS`·`UNKNOWN` → `SUCCEEDED` | 취소 답이나 조회에 이 환불의 결제사 취소가 있다 |
| `IN_PROGRESS` → `UNKNOWN` | 취소 답이 판단할 수 없음이다. 또는 보낸 지 90초가 지나도 `IN_PROGRESS`라 대사가 집었다(`pendingAnswer` = `NO_ANSWER`) |
| `IN_PROGRESS` → `MANUAL_REVIEW` | 취소 답이 취소될 수 없음이거나 금액이 다름이다(F02-FR-008) |
| `UNKNOWN` → `MANUAL_REVIEW` | '조회로 정하기'가 사람이 처리로 갈랐다(F02-FR-008) |
| `READY`·`IN_PROGRESS`·`UNKNOWN` → `MANUAL_REVIEW` | 열린 지 1시간이 됐다(`UNSETTLED_TOO_LONG`). 토스를 부르지 않는다(F02-FR-008) |
| `MANUAL_REVIEW` → `SUCCEEDED` | 넘긴 뒤 조회에 이 환불의 결제사 취소가 있다(F02-FR-008, F02-SCN-038). 결제사 취소로 완료하는 전이라 `transactionKey`가 있어야 한다 |

- `SUCCEEDED`에서 나가는 전이는 없다(F02-FR-009).
- `MANUAL_REVIEW` 환불로는 토스에 취소를 보내지 않는다(F02-FR-008). 나가는 길은 넘긴 뒤 조회가 이 환불의 결제사 취소를 찾는 것과 운영자의 완료 기록(#438) 둘이고, 둘 다 `SUCCEEDED`로 간다. 운영자 완료 기록은 위 표에 없는 다른 전이로, #438이 만든다.
- 실패로 끝나는 상태가 없다(F02-FR-009).
- 모든 전이는 `Refund`의 메서드로만 한다. 받을 수 없는 상태에서 부르면 바꾸지 않았다는 값을 돌려준다. 상태를 바꾸지 않는 행 변경(대사·넘긴 뒤 조회의 집기, `ANSWER_MISMATCH` 보류, 완료 알림 시각)도 `Refund` 메서드로 한다. 대사의 집기는 보낸 지 90초가 지난 `IN_PROGRESS`를 함께 `UNKNOWN`(`NO_ANSWER`)으로 바꾼다.
- 도메인은 로그를 남기지 않는다. 표가 "에러 로그"라고 한 결과는 값으로 돌려주고, 받은 서비스나 usecase가 남긴다.
- 어느 전이를 할지는 도메인 판정 `RefundRecheckPolicy`가 정한다. 입력은 지금 상태, `pendingAnswer`, 취소 답의 뜻이나 조회 결과, 보내기 멈춤이 지났는지이고, 출력은 완료·사람이 처리(까닭)·보류(`pendingAnswer`)·같은 키로 다시·새 키로 다시·그대로 둠이다. 보류는 '취소 답'의 판단할 수 없음 줄과 '조회로 정하기'의 `ANSWER_MISMATCH` 줄이 내며, `IN_PROGRESS`를 `UNKNOWN`으로 바꾸거나 `UNKNOWN`의 `pendingAnswer`만 바꾼다. 시도 번호를 올릴지는 이 출력으로만 정한다.
- 정책의 입력은 `payment/domain`의 타입이다. 취소 답의 뜻은 `PgCancelAnswer`(성립·취소될 수 없음(까닭)·금액이 다름·판단할 수 없음(`pendingAnswer`)), 조회 결과는 `PgRefundLookup`이다. port DTO는 이 타입을 싣기만 하고, usecase가 그대로 넘긴다. 토스 코드 → 뜻은 어댑터 테스트가 아래 '취소 답' 표로, 뜻 → 전이는 정책 단위 테스트가 '취소 답'의 갈래 열·'조회로 정하기'·'넘긴 뒤 조회' 표의 모든 줄로 본다.

### 근거가 낡았으면 바꾸지 않는다

조회나 토스 답을 근거로 한 전이는 그 근거를 만들기 전에 본 환불과 지금 행이 같을 때만 한다.

- 집기는 집을 때 본 상태·시도 번호·대사 횟수를 들고, 커밋할 때 행이 그대로인지 본다. 다르면 부르지 않고 물러난다. 대사의 조회는 집기를 커밋한 뒤에 하므로, 조회 결과로 하는 다음 전이도 그 집기의 값과 대조한다.
- 답 반영은 그 답을 받은 요청의 시도 번호와 집을 때 찍은 `lastRequestedAt`을 들고, 환불이 아직 `IN_PROGRESS`이고 둘이 같을 때만 한다. 같은 토스 멱등 키로 다시 집으면 `lastRequestedAt`이 바뀌므로 앞 집기의 늦은 답은 반영되지 않는다.
- 1시간 넘기기는 대상을 고를 때 본 상태·시도 번호·대사 횟수와 대조한다. 넘긴 뒤 조회도 집기의 값과 대조한다.
- 집기 메서드는 커밋할 상태·시도 번호·대사 횟수·`lastRequestedAt`을 근거 값으로 돌려준다. "집기의 값"은 이 값이다. `Refund`가 찍는 시각은 DB 컬럼과 같은 마이크로초로 잘라 찍어, 근거 값과 저장된 값이 같게 한다. 뒤의 전이와 `Payment.confirmRefundByPg`는 근거 값과 기대 상태를 함께 받아 지금 행과 대조한다. 기대 상태는 답 반영이 `IN_PROGRESS`, 대사가 `UNKNOWN`, 넘긴 뒤 조회가 `MANUAL_REVIEW`다.
- 대조는 환불 행 낙관 락과 함께 한다. 답 반영이 낙관 락에 지면 다시 읽어 위 대조를 다시 하고, 세 번 다 지면 그 상태로 둔다. 90초 뒤 대사가 조회로 정한다. 다시 시도는 트랜잭션 밖의 usecase가 서비스를 새로 불러 한다(`docs/conventions/optimistic-lock.md` 3.4).

---

## 토스 답 나누기

토스 코드로 가르는 일은 토스 어댑터 안에서만 하고, 어댑터는 답의 뜻(`PgCancelAnswer`)과 조회 결과(`PgRefundLookup`)를 넘긴다. 토스 코드는 승인의 `reason`처럼 결제사 이름이 없는 기록·알림용 문자열로만 함께 싣고, 어댑터 밖에서 이 문자열로 분기하지 않는다. 코드 목록은 토스 'API 에러 코드' 문서에서 뜻으로 골랐다(2026-12-04에 확인했다). 늘릴 때는 문서의 문구를 함께 적는다. "토스 문서에 있는 코드"는 같은 문서의 '전체 에러 목록'(2026-12-05에 확인한 143개, 사본은 `toss-error-codes.md`)이고, 어댑터가 이 목록을 상수로 둔다.

### 취소 답

위에서부터 처음 맞는 줄로 정한다.

| 토스 답 | 토스 문서 문구 | 갈래 | 환불 | `pendingAnswer` |
| --- | --- | --- | --- | --- |
| 200이고 응답 `cancels[]`에 이 환불의 결제사 취소가 있다 | — | 성립 | `SUCCEEDED`. 둘 이상이면 아래 '이 환불의 결제사 취소' | — |
| 200이고 이 환불의 표시가 붙은 `DONE` 취소가 있는데 금액이 다르다 | — | 금액이 다름 | `MANUAL_REVIEW`(`PG_CANCEL_AMOUNT_MISMATCH`), 에러 로그 | — |
| 200인데 이 환불의 표시가 붙은 취소가 없거나 `DONE`이 아니다 | — | 판단할 수 없음 | `UNKNOWN`, 에러 로그 | `ANSWER_MISMATCH` |
| 연결 실패, 읽기 시간 초과, 본문을 못 읽음, 토스 오류 코드가 없는 답(앞단의 502·504 등) | — | 판단할 수 없음 | `UNKNOWN` | `NO_ANSWER` |
| 409 `IDEMPOTENT_REQUEST_PROCESSING` | 같은 멱등키의 앞 요청이 처리 중 | 판단할 수 없음 | `UNKNOWN` | `IN_FLIGHT` |
| 403 `EXCEED_MAX_REFUND_DUE` | 환불 가능한 기간이 초과했습니다 | 취소될 수 없음 | `MANUAL_REVIEW`(`CANCEL_DEADLINE_EXPIRED`) | — |
| 403 `NOT_ALLOWED_PARTIAL_REFUND` | 에스크로 주문, 현금 카드 결제 등의 사유로 부분 환불이 불가합니다 | 취소될 수 없음 | `MANUAL_REVIEW`(`CANCEL_NOT_ALLOWED`) | — |
| 403 `NOT_SUPPORTED_REFUND` | 환불 가능한 상점이 아닙니다 | 취소될 수 없음 | `MANUAL_REVIEW`(`CANCEL_NOT_ALLOWED`) | — |
| 400 `REFUND_REJECTED` | 환불이 거절됐습니다. 결제사에 문의 부탁드립니다 | 취소될 수 없음 | `MANUAL_REVIEW`(`PG_REFUND_REJECTED`) | — |
| 400 `ALREADY_CANCELED_PAYMENT`, 400 `ALREADY_REFUND_PAYMENT`, 403 `NOT_CANCELABLE_AMOUNT`, 400 `NOT_MATCHES_REFUNDABLE_AMOUNT`, 403 `NOT_CANCELABLE_PAYMENT` | 이미 취소된 결제 입니다 / 이미 환불된 결제입니다 / 취소 할 수 없는 금액 입니다 / 잔액 결과가 일치하지 않습니다 / 취소 할 수 없는 결제 입니다 | 판단할 수 없음 | `UNKNOWN` | `CLAIMED_CANCELED` |
| 토스 오류 코드가 실렸지만 '전체 에러 목록'에 없는 코드 | — | 판단할 수 없음 | `UNKNOWN`, 에러 로그 | `NO_ANSWER` |
| '전체 에러 목록'에 있는 그 밖의 코드. 예: 400 `INVALID_REQUEST`, 500 `FAILED_REFUND_PROCESS`, 400 `ALREADY_REFUNDING_PAYMENT`·`ALREADY_PROCESSING_REQUEST`, 401 `UNAUTHORIZED_KEY`, 400 `INVALID_API_KEY`, 403 `FORBIDDEN_CONSECUTIVE_REQUEST`·`EXCEED_MAX_REFUND_AMOUNT`, 404 `NOT_FOUND_PAYMENT` | 예: 은행 응답시간 지연이나 일시적인 오류로 환불요청에 실패했습니다 / 이미 환불 중인 결제입니다 | 판단할 수 없음 | `UNKNOWN` | `REJECTED` |

- `NOT_CANCELABLE_PAYMENT`는 문구만으로 "다른 경로로 이미 전액 취소됨"과 갈리지 않아 조회를 거친다.
- `ALREADY_REFUNDING_PAYMENT`·`ALREADY_PROCESSING_REQUEST`는 같은 결제의 다른 요청 때문에 이 요청을 처리하지 않았다는 답이다. 토스는 오류 답도 그 멱등 키의 답으로 남기므로 같은 키로는 풀리지 않는다.
- 401 `UNAUTHORIZED_KEY`·400 `INVALID_API_KEY`는 인증 실패다. 어댑터가 인증 실패 표시를 함께 넘기고, 배치는 그 차례의 나머지를 부르지 않는다(`architecture.md` '인증 실패').
- 문서에 없는 코드는 토스가 요청을 처리했는지 알 수 없어 같은 키로 다시 보낸다. 토스 문서는 오류 뒤 원인을 확인하지 않고 멱등 키를 바꾸는 것을 위험하다고 한다. 같은 오류가 이어지면 1시간에 사람이 처리로 넘어가고 돈은 나가지 않는다.
- 코드 없는 429는 위 "토스 오류 코드가 없는 답" 줄로 같은 키에 간다. 토스 문서는 취소 API의 429를 말하지 않아 요청을 막았는지 알 수 없고, 같은 키면 막혔든 아니든 돈이 두 번 나가지 않는다.
- 서킷이 실패로 세는 것은 연결 실패, 읽기 시간 초과, 429, 5xx다. 승인과 같다.

### 조회로 정하기

열린 지 1시간이 안 된 `UNKNOWN`과 보낸 지 90초가 지난 `IN_PROGRESS`는 차례마다 결제 키로 먼저 조회한다. 위에서부터 처음 맞는 줄로 정한다. 열린 지 55분이 지났으면 다시 보내는 두 줄은 "그대로 둔다"로 바뀐다.

| 조회 결과 | `pendingAnswer` | 환불 |
| --- | --- | --- |
| 이 환불의 결제사 취소가 있다 | 무관 | `SUCCEEDED` |
| 이 환불의 표시가 붙은 `DONE` 취소가 있는데 금액이 다르다 | 무관 | `MANUAL_REVIEW`(`PG_CANCEL_AMOUNT_MISMATCH`), 에러 로그 |
| 이 환불의 표시가 붙은 취소가 있는데 `DONE`이 아니다 | 무관 | 그대로 두고 `pendingAnswer` = `ANSWER_MISMATCH`, 에러 로그 |
| 조회가 답을 못 받았거나 결제를 못 찾았다 | 무관 | 그대로 둔다 |
| 이 환불의 취소가 없고, 결제 잔액(`balanceAmount`)이 이 환불 금액보다 적다 | `REJECTED`·`CLAIMED_CANCELED` | `MANUAL_REVIEW`(`REFUNDABLE_AMOUNT_EXCEEDED`) |
| 없다 | `CLAIMED_CANCELED` | `MANUAL_REVIEW`(`REFUNDABLE_AMOUNT_EXCEEDED`) |
| 없다 | `ANSWER_MISMATCH` | 그대로 둔다. 보내지 않는다 |
| 없다 | `NO_ANSWER`·`IN_FLIGHT` | 같은 토스 멱등 키로 다시 보낸다 |
| 없다 | `REJECTED` | 시도 번호를 올린 새 토스 멱등 키로 보낸다 |

- 잔액 줄이 취소될 수 없음인 까닭: 한 결제의 우리 환불 금액 합은 승인 금액을 넘지 않는다. 그래서 토스가 이 요청을 처리하지 않았다고 답했고 이 환불의 취소가 없는데 잔액이 이 환불 금액보다 적으면 다른 경로의 취소가 있고, 몇 번을 보내도 받아들여지지 않는다. 토스가 처리했다고 답했거나 답을 받지 못했으면 잔액이 줄어든 까닭이 이 환불의 취소일 수 있어 이 줄을 쓰지 않는다.
- 같은 키로 다시 보내기 전에도 조회하는 까닭은 ADR-L8에 있다.
- 조회가 인증 실패면 그대로 두고 그 차례의 나머지를 부르지 않는다.

### 넘긴 뒤 조회

토스에 보낸 적 있는 `MANUAL_REVIEW`는 '시간 규칙'의 기준 시각에서 10분마다 결제 키로 조회한다. 새 취소는 보내지 않는다.

| 조회 결과 | 환불 |
| --- | --- |
| 이 환불의 결제사 취소가 있다 | `Payment.confirmRefundByPg`로 `SUCCEEDED`. 완료 알림은 환불 통지가 보낸다 |
| 그 밖(금액이 다름, 표시가 붙은 취소가 없거나 `DONE`이 아님, 답을 못 받음) | 그대로 둔다 |

- 조회가 인증 실패면 그 차례의 나머지를 부르지 않는다.
- 완료 알림은 운영자에게 돌려받을 몫을 알리는 알림이다. 환불 통지가 `SUCCEEDED`이고 `pgTransactionId`가 있고 `completionNotifyAt`이 비었으며 `reviewCode`가 있거나 `pgDuplicateCancel`이 켜진 환불을 골라 보내고, 보내는 데 성공한 뒤 `completionNotifyAt`을 찍는다. 실패하면 다음 차례에 다시 보낸다. 이 조건은 `Refund`의 판정 메서드 하나로 두고, 보내기 직전에 다시 읽은 환불도 그 메서드로 본다.

### 이 환불의 결제사 취소

`cancels[]`에서 다음을 모두 만족하는 항목이다. 이 정의의 정본은 이 절이고, 다른 문서는 여기를 가리킨다.

- `cancelReason`이 `[<환불 키>-`로 시작한다. 환불 키는 모두 `RF-` + 32자로 길이가 같아, 한 환불 키가 다른 환불 키의 앞부분이 되지 않는다.
- `cancelStatus`가 `DONE`이다.
- `cancelAmount`가 이 환불 금액과 같다. 취소 요청에 언제나 환불 금액을 `cancelAmount`로 실으므로, 토스가 문서대로 동작하면 다를 수 없다.

만족하는 항목이 둘 이상이면 같은 환불이 결제사에서 두 번 취소된 것이다. 환불은 `SUCCEEDED`로 하고 `canceledAt`이 가장 이른 항목의 `transactionKey`를 남긴다. `pgDuplicateCancel`을 켜고 `pgDuplicateDetail`에 모든 항목의 `transactionKey`를 남기고, 서비스가 에러 로그를 남긴다. `reviewCode`는 건드리지 않아, 사람이 처리를 거친 환불이면 그 까닭이 남는다. 완료 알림이 운영자에게 돌려받으라고 알린다. 이 규칙은 완료를 정하는 그 답이나 조회에 둘 다 보일 때만 작동한다. 완료 뒤 늦게 드러나는 취소는 다시 조회하지 않아 잡지 못하며, ADR-L2 결과의 받아들인 위험이다. 어댑터가 만족하는 항목을 모두 넘긴다.

---

## 주문 취소 요청 대조

같은 취소 멱등 키로 다시 온 요청은 앞 요청이 "품목을 골랐는지"와 고른 품목별 수량으로 대조한다.

| 앞 요청 | 이번 요청 | 결과 |
| --- | --- | --- |
| 고르지 않음 | 고르지 않음(본문 없음·빈 목록) | 같다 |
| 고르지 않음 | 품목을 골랐다 | 다르다 |
| 품목을 골랐다 | 고르지 않음 | 다르다 |
| 품목을 골랐다 | 품목을 골랐다 | 품목별 수량이 같으면 같다. 순서는 보지 않는다 |

---

## 취소 요청을 받을 때

가져온 계약 '판정 순서'를 이 코드로 답한다.

| 순서 | 조건 | 코드 |
| --- | --- | --- |
| 1 | 로그인하지 않았다 | `UNAUTHORIZED` |
| 2 | `Idempotency-Key`가 없거나 비었거나 64자를 넘는다, 주문 번호가 양의 정수가 아니다, 품목 줄의 번호가 없거나 양의 정수가 아니다, 품목 줄의 수량이 없거나 정수가 아니다 | `INVALID_REQUEST` |
| 3 | 주문이 없거나 남의 것이다 | `ORDER_NOT_FOUND` |
| 4 | 취소 멱등 키가 이 회원의 다른 주문의 환불에 묶여 있거나, 이 주문의 환불에 다른 품목·수량으로 묶여 있다 | `CANCEL_IDEMPOTENCY_KEY_CONFLICT` |
| 4 | 취소 멱등 키가 이 주문의 환불에 같은 품목·수량으로 묶여 있다 | 그 환불의 결과 |
| 5 | 주문이 결제 완료가 아니다 | `ORDER_NOT_CANCELLABLE` |
| 6 | 같은 품목이 두 줄, 그 주문에 없는 품목, 수량이 1보다 작다 | `CANCEL_ITEMS_INVALID` |
| 6 | 남은 수량보다 많다 | `CANCEL_QUANTITY_EXCEEDED` |
| 7 | 그 밖 | 받아들인다 |

순서 6의 검사는 `Order.planCancellation` 한 관문이 한다. 줄 목록 전체에서 `CANCEL_ITEMS_INVALID` 조건(같은 품목 두 줄, 그 주문에 없는 품목, 수량 1 미만)을 먼저 보고, 없을 때 남은 수량을 본다. 같은 품목 두 줄과 수량 1 미만은 지금 컨트롤러가 주문 확인 전에 거르는데, 순서 3보다 뒤에서 답하도록 이 관문으로 옮긴다.

---

## 불변식

가져온 요구(F02-FR-002·003·004·009·011)의 불변식을 지키는 자리:

- 환불 금액 합 ≤ 승인 금액: 환불을 열 때 `Payment`가 검사한다.
- 서버가 보낸 취소로 취소된 금액 합 ≤ 환불 금액 합: 취소 요청에 언제나 환불 금액을 싣고, 새 토스 멱등 키는 토스가 문서에 있는 코드로 이 요청을 처리하지 않았다고 답했고 조회에도 없을 때만 낸다. 그 코드 뒤에도 토스가 취소를 성립시켜 두었다면 이중 취소가 되는 위험은 ADR-L2 결과에 적었다. 둘 다 보일 때의 처리와 늦게 드러나는 경우는 '이 환불의 결제사 취소'에 있다.
- 결제사 취소 하나는 많아야 한 환불에 속하고, 완료로 만든 환불 금액 합은 취소된 금액 합을 넘지 않는다: '이 환불의 결제사 취소'가 환불 키와 금액으로 가른다.
- 취소 멱등 키 하나는 많아야 한 환불에 묶인다: 회원 취소는 `(회원 번호, 취소 멱등 키)` 유일 제약, 시스템 환불은 `(결제, 요청자, 사유)` 유일 제약.
- `SUCCEEDED`는 다시 바뀌지 않는다: `Refund`의 전이 메서드가 막는다.
