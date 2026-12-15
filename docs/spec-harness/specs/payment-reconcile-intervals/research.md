# Research: payment-reconcile-intervals

## 대상 조회의 실행 계획 (2026-12-15 측정, 간격표를 바꾼 뒤 다시 잼)

- 환경: 로컬 컨테이너 MySQL 8.0.46, Flyway V1~V19로 만든 스키마, `tbl_payment` 10만 건. 측정 뒤 컨테이너를 지웠다.
- 조회: `JpaPaymentRepository`의 두 대상 조회와 같은 조건의 SQL에 간격표 `0s,10s,30s,2m,3m,5m,10m`의 임계 시각을 넣었다. 상태 2개 × 집은 횟수 구간 7개로 한 회차 14번이다.

| 확인 중인 결제 | 실행 계획 | 14번 합계 | 읽은 행 |
| --- | --- | --- | --- |
| 10건 | 14번 모두 `range`, `idx_payment_status_reconcile` | 0.35ms | 조회마다 1건 이하 |
| 1,000건 | 14번 모두 `range`, `idx_payment_status_reconcile` | 1.31ms | 조회마다 200건 이하 |

- 합계는 조회마다 `EXPLAIN ANALYZE`를 5번 돌린 중앙값을 더한 것이다. 네트워크와 애플리케이션의 시간은 들지 않는다.
- 이 인덱스를 못 쓰게 하면 조회 한 번이 24ms쯤 걸렸다.
