# Architecture: resend-unreached-approval

---

## 개요

- 대사의 다시 확인 뒤에 승인을 다시 보내는 단계가 생긴다. 회원 승인 요청의 동작은 그대로다.

## 변경 대상

| 레이어 | 무엇 | 변경 |
| --- | --- | --- |
| domain | `PgLookupOutcome`, `PgLookupAnswer` | 승인 전 갈래 `AWAITING_APPROVAL`을 더한다 |
| domain | `PgLookupVerdict` | 승인 전 답을 지금의 끝나지 않은 답과 같이 판정한다 |
| domain | `ApprovalResendPolicy` (새로) | 다시 보낼지 정한다. 승인 가능 시간 10분을 가진다 |
| domain | `Payment` | `decline`과 `markUnknown`이 확인 중 두 상태를 받는다 |
| application | `PgLookupResult` | 승인 전 상태를 더한다 |
| application | `PaymentGatewayPort.approve` | 부르는 자리(`PgCallSource`)를 받는다 |
| application | `SendApprovalUseCase` (새로) | 승인을 부르는 일과 답을 반영하는 일. `ApprovePaymentUseCase`에서 옮긴다 |
| application | `ApprovePaymentUseCase` | 옮긴 자리를 쓴다. 서킷과 그 자리의 다시 확인은 그대로 가진다 |
| application | `ResolveLookupUseCase` | 다시 확인한 답을 돌려준다 |
| application | `ReconcilePaymentUseCase` | 다시 확인한 뒤 정책이 허락하면 승인을 다시 보낸다 |
| infrastructure | `TossResponseClassifier` | 토스 `IN_PROGRESS`를 승인 전으로 가른다. 409 `IDEMPOTENT_REQUEST_PROCESSING`의 문구를 거절 사유로 쓰지 않는다 |
| infrastructure | `TossClient`, `TossPaymentGatewayAdapter` | 승인의 읽기 제한 시간을 부르는 자리로 고른다. 회원 요청 10초, 대사 5초 |

## 설계 방향

- **다시 보낼지는 조회 뒤에 다시 읽은 시도로 정한다.** 시각도 그때 읽는다. 조회하는 사이 시도가 끝나거나 10분이 지날 수 있다.
- **실패로 끝내는 답이면 보내지 않는다.** 실패를 커밋하지 못해 시도가 확인 중으로 남았어도 같다. `ApprovalResendPolicy`는 `PgLookupVerdict`가 그 답에 할 일이 없다고 판정할 때만 허락한다.
- **보내는 금액은 시도의 주문 금액(`Payment.amount`)이다.** 회원 승인 요청은 결제창 금액이 주문 금액과 같을 때만 승인을 보내므로 첫 승인과 같은 값이다.
- **대사의 승인은 서킷을 거치지 않는다.** 대사의 조회와 같다.
- **대사가 다시 보낸 뒤에는 그 자리에서 또 조회하지 않는다.** 판단할 수 없으면 다음 대사가 다시 확인한다.

## 데이터 흐름

대사 한 건:

1. [트랜잭션 안] 집은 시각과 횟수를 커밋한다.
2. [트랜잭션 밖] 결제 키로 조회한다.
3. [트랜잭션 안] 조회 답을 반영한다.
4. 시도를 다시 읽고 `ApprovalResendPolicy`로 다시 보낼지 정한다. 아니면 끝낸다.
5. [트랜잭션 안] 승인 호출 기록을 남긴다. 실패하면 보내지 않고 끝낸다.
6. [트랜잭션 밖] 결제 번호를 멱등키로 승인을 보낸다.
7. [트랜잭션 안] 승인 답을 반영한다. 승인이면 `ResolveLookupUseCase.apply`, 분명한 거절이면 `PaymentService.decline`, 판단할 수 없으면 `PaymentService.markUnknown`이다.
8. [트랜잭션 안] 호출 기록에 결과를 남긴다.

회원 승인 요청은 5~8을 같은 자리로 처리하고, 부른 직후 서킷에 결과를 알리며, 판단할 수 없는 답을 받았으면 그 자리에서 한 번 조회한다. 지금과 같은 순서다.

## 예외 및 실패 처리

| 실패 | 처리 |
| --- | --- |
| 조회 답을 받지 못함 | 다시 보내지 않고 다음 대사를 기다린다 |
| 승인 호출 기록 저장 실패 | 로그를 남기고 보내지 않는다. 확인 중으로 둔다 |
| 승인 답 반영 실패 | 로그를 남기고 확인 중으로 둔다. 다음 대사가 조회해 끝낸다 |
| 호출 결과 기록 실패 | 로그만 남긴다 |
| 그 밖의 예외 | 대사의 건별 처리가 잡아 로그를 남기고 다음 건으로 넘어간다 |

## 테스트 포인트

- 다시 보낼지의 판정: 10분이 되는 때, 10분이 지난 때, 상태, 결제 번호, 조회 답의 갈래
- 실제 DB에서 대사 한 번으로 완료·실패·결과 불명이 되는 것과 호출 기록의 수
- 실제 DB에서 두 흐름이 겹쳐 다시 보내도 완료가 하나인 것
- 토스 답의 갈래: `IN_PROGRESS`·`READY`·`WAITING_FOR_DEPOSIT`, 409 `IDEMPOTENT_REQUEST_PROCESSING`
- 부르는 자리마다 쓰는 읽기 제한 시간
- 회원 승인 요청의 기존 테스트가 그대로 통과하는 것
