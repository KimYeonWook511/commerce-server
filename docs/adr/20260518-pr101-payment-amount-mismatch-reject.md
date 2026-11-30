# PaymentAttempt 멱등 재요청 amount mismatch는 명시적 예외로 거부한다

- Status: superseded by [20260816-pr305-payment-row-absorbs-reservation](20260816-pr305-payment-row-absorbs-reservation.md)
- Date: 2026-05-18
- 대체 설명: 멱등 키를 이루던 결제 시도 테이블이 없어졌다. 다시 결제하면 직전의 `READY` 결제를 종결하고 새 결제 행과 새 결제 키를 만든다. 같은 요청 키로 금액이 다른 결제 시작이 오면 거부한다.

## Context

- **배경**: 기존에는 unique 제약 충돌 시 catch 블록에서 기존 attempt를 그대로 반환했다. amount가 다른 경우에도 침묵 처리되어 호출자 측 산출 오류나 PG 응답 검증/보상 취소 흐름에서 어떤 amount를 기준으로 삼을지 모호해진다. 멱등성 계약("같은 요청 → 같은 결과") 위반이 가시화되지 않는 문제다.
- **이유**: 호출자 측 mismatch(내부 원인)는 PG 응답 mismatch(`PAYMENT_AMOUNT_MISMATCH`, 400, 외부 원인)와 의미·모니터링 기준이 다르다. 별도 코드로 분리하면 알람/대시보드에서 원인 추적이 가능하다. 409 Conflict는 "이미 기록된 상태와 충돌한다"는 의미가 정확하다. amount 변경이 필요하면 새 `merchantPayKey`로 새 요청을 발급하는 게 정상 흐름이다.

## Decision

`(merchantPayKey, provider, paymentId, type)` 멱등 키에 대한 재요청이 기존 attempt의 amount와 다르면 `PAYMENT_ATTEMPT_AMOUNT_MISMATCH`(409 Conflict)를 던진다. 기존 attempt 상태(REQUESTED/FAILED/SUCCEEDED)와 무관하게 적용한다.

## Consequences

- **트레이드오프**: 호출자가 잘못된 amount로 재시도하면 즉시 4xx로 실패한다. 기존에는 침묵 처리되어 후속 흐름에서 뒤늦게 발견될 수 있었다.
- **후속** (`payment-order-redesign` task, → PR#205): 본 결정의 *재요청* 의미는 `payment-order-redesign` task 에서 *PaymentReservation 신규 발급* 으로 명확히 정리됐다. `Reservation.amount` 는 불변이며, amount mismatch 는 *새 Reservation (새 merchantPayKey)* 으로 표현된다. 기존 "amount 변경이 필요하면 새 `merchantPayKey`로 새 요청을 발급하는 게 정상 흐름이다" 표현은 이 결정의 반영이다.
