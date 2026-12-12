# 결제 행은 낙관 락으로 지키고 자동 재시도는 주문 만료 배치와 결제 API의 다시 판정에 둔다

- Status: superseded by [20261212-pr454-order-cancel-contention-redecide](20261212-pr454-order-cancel-contention-redecide.md)
- Date: 2026-12-03
- 대체 설명: 주문 취소와 환불의 결제사 답·조회 결과 반영에도 자동 재시도를 둔다.

## Context

PR#431의 "결제 행은 낙관 락으로 지키고 자동 재시도는 주문 만료 배치에만 둔다"를 대체한다. 그 결정은 요청 흐름과 대사에 자동 재시도 루프를 두지 않았다. 이번 작업에서 결제 시작·승인 요청·결제사 답 반영이 경합에 지면 최대 세 번 처음부터 다시 판정하게 됐다(같은 작업의 결정 "회원 결제 요청이 경합에 지면 처음부터 다시 판정해 계약의 코드로 답한다").

## Decision

- `Payment`에 `@Version Long version`을 둔다. 같은 행 동시 전이(succeed vs fail 등)의 lost update를 `@Version` 불일치(`OptimisticLockException`)로 감지한다.
- 결제 시작·승인 요청과 결제사 답 반영(회원 요청과 대사 모두)은 경합에 지면 처음부터 다시 판정한다. 그 밖의 요청 흐름과 대사가 건을 집는 자리에는 자동 재시도 루프를 두지 않는다.
- 주문 만료 배치도 재시도한다. 만료 반영(`ExpireOrderService`)은 결제의 충돌을 도메인 예외로 바꾸지 않고 저장하고, 배치(`OrderExpirationBatchConfig`)가 그 예외를 재시도하고 건너뛴다.
- 승인을 반영할 때 주문 행을 잠그는 것(`findByIdForUpdate`)은 결제와 주문을 함께 바꾸고 승인 반영을 차례로 처리하려는 것이라 유지한다.

## Consequences

- 만료 반영이 충돌을 도메인 예외로 바꾸면 배치의 재시도가 그 예외를 알아보지 못한다.
- 만료는 같은 회차의 재시도에 기대지 않는다. 재시도에서도 지면 다음 회차가 다시 판정한다.
