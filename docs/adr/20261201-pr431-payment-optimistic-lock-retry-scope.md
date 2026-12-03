# 결제 행은 낙관 락으로 지키고 자동 재시도는 주문 만료 배치에만 둔다

- Status: superseded by [20261203-pr437-payment-optimistic-lock-retry-scope](20261203-pr437-payment-optimistic-lock-retry-scope.md)
- Date: 2026-12-01

## Context

`Payment`는 여러 흐름이 동시에 전이시키므로, 버전이 없으면 한쪽의 갱신이 다른 쪽을 덮는다. 짧은 트랜잭션과 낮은 충돌에서는 행을 잠그는 것보다 낙관 락이 맞다.

이 ADR은 `Payment`에 `@Version` 낙관 락을 둔 결정(→ PR#245)을 대체한다. 그 결정은 자동 재시도 루프를 두지 않았는데, 주문 만료가 결제를 함께 종결하게 되면서(→ PR#344) 결제 행의 충돌이 만료 배치가 이미 하던 재시도에 들어갔다. 결제를 다시 시작하는 것만으로 주문 만료가 무기한 밀리는 문제를 고치며 그 처리를 그대로 쓴 것이다.

## Decision

`Payment`에 `@Version Long version`을 둔다. 같은 행 동시 전이(succeed vs fail 등)의 lost update를 `@Version` 불일치(`OptimisticLockException`)로 감지한다.

요청 흐름과 대사(결제사 기록을 읽어 결과를 확정하는 작업)에는 자동 재시도 루프를 두지 않는다. 충돌은 흡수하거나 전파한다.

주문 만료 배치만 예외다. 만료 반영(`ExpireOrderService`)은 결제의 충돌을 도메인 예외로 바꾸지 않고 저장하고, 배치(`OrderExpirationBatchConfig`)가 그 예외를 재시도하고 건너뛴다.

## Consequences

- 만료 반영이 충돌을 도메인 예외로 바꾸면 배치의 재시도가 그 예외를 알아보지 못한다.
- 만료는 같은 회차의 재시도에 기대지 않는다. 재시도에서도 지면 다음 회차가 다시 판정한다.
- 승인을 반영할 때 주문 행을 잠그는 것(`findByIdForUpdate`)은 결제와 주문을 함께 바꾸고 승인 반영을 차례로 처리하려는 것이라 유지한다.
- 결제 행 낙관 락은 환불 한도 합산을 들일 때 다시 판단해 유지했다(→ PR#305).
