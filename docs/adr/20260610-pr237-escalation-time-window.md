# escalation은 새 상태 대신 대사 스캔 시간 윈도우 상한으로 자동 제외한다

- Status: superseded by [20260816-pr305-unbounded-result-recovery-history-first](20260816-pr305-unbounded-result-recovery-history-first.md)
- Date: 2026-06-10
- 대체 설명: 회수를 멈추는 시간 상한을 두지 않는다. 하한은 상태별 대사 유예와 회차별 간격으로 바뀌었다([20260816-pr305-reconcile-three-timestamps-and-precommit](20260816-pr305-reconcile-three-timestamps-and-precommit.md)).

## Context

`MANUAL_REVIEW` 상태 철회(→ PR#237) 후, 상한 초과 건을 자동 대사에서 빼는 수단이 없으면 스캔이 매 주기 같은 건을 재조회해 무한 재시도·PG 호출 낭비가 된다. 또한 스캔 하한을 UNKNOWN/REQUESTED 공통으로 두면 진입 지연(15분) 전 REQUESTED가 정렬 앞단을 차지해 뒤 후보가 고사한다.

- **이유**: 정책이 시간으로 하던 escalation 분류와 진입 지연을 스캔 쿼리가 윈도우로 흡수한다. 하한을 대사 임계 정책의 UNKNOWN/REQUESTED 분리 결정(→ PR#224)과 일치시켜 고사를 막고, 새 상태 없이 무한 재시도를 막아 "status는 사실만" 담는다는 기존 결정(→ PR#236)의 정신과 일치한다.

## Decision

자동 대사 스캔을 시간 윈도우로 제한한다 — 하한은 진입 지연(UNKNOWN ≈1분, REQUESTED ≈15분), 상한은 escalation(≈6시간). 상한을 넘긴 미확정 건은 스캔 대상에서 빠지고 `UNKNOWN`/`REQUESTED`로 남는다. "자동 대사 대상이냐"를 status가 아니라 **시간 윈도우**가 정의한다.

## Consequences

상한 초과 건은 자동 대사에서 제외되나 운영 가시성(통지·조회)은 이번 범위 밖이다(후속 #238). 윈도우 내 누적으로 인한 starvation/backoff와 스캔 인덱스·승인/취소 테이블 분리는 후속 #239.

관련: 대사 임계 분리 결정(→ PR#224), MANUAL_REVIEW 상태 미도입 결정(→ PR#237), #238, #239.
