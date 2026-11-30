# 대사 배치에 분산 락을 이번엔 도입하지 않는다

- Status: accepted
- Date: 2026-06-10
- 부분 대체: PR#305. 아래 Decision 중 **`uk_payment_approved_order_key`로 이중 성공 확정을 막는 것**이 활성 슬롯의 유일 제약으로 대체됐다([20260816-pr305-payment-active-slot-acquire-at-start](20260816-pr305-payment-active-slot-acquire-at-start.md)). 같은 결제의 중복 대사는 회차 재확인과 낙관 락이 막는다(PR#333, [20260904-pr333-reconcile-claim-two-guards](20260904-pr333-reconcile-claim-two-guards.md)). 나머지(분산 락을 두지 않는 것, 이중 처리를 멱등성으로 방어하는 것)는 유지된다.

## Context

현재 모든 스케줄러(outbox·만료)가 분산 락 없이 단일 인스턴스 전제로 동작한다.

- **이유**: 돈 정합성의 1차 안전장치는 분산 락이 아니라 멱등성이며, 멱등성은 분산 락 없이도 이중 처리를 안전하게 만든다. 즉시 도입은 의존성·설정 부담을 더하고 기존 패턴과 어긋난다.

## Decision

다중 인스턴스 중복 실행 방지용 분산 락(ShedLock)을 도입하지 않는다. 이중 처리는 멱등성으로 방어한다(`uk_payment_approved_order_key`가 이중 성공 확정을 차단, 상태 전이는 멱등 가드). 다중 인스턴스 운영 진입 시 도입을 후속 과제로 남긴다.

## Consequences

구성이 가볍고 일관되나, 다중 인스턴스 전환 시점에 ShedLock 추가가 필요하다(후속 과제 명시).

관련: 대사를 `@Scheduled` 서비스 루프로 구현하는 결정(→ PR#237), #230(`uk_payment_approved_order_key`), Epic #208.
