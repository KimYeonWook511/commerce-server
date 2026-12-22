# 상품 목록 조회

트래픽 가정(`load-test/README.md`의 "트래픽 가정")의 조회 속도에서 `GET /products`가 어떻게 응답하는지 측정한다. 시드는 공통 시드(`load-test/seed/products.sql`)만 쓴다.

```bash
load-test/run.sh product-list
```

| 구간 | 시간 | 요청 | 보는 metric |
|---|---|---|---|
| 워밍업 | 0~30초 | 조회 초당 50건 | 보지 않는다 |
| 기준 | 30초~1분 30초 | 조회 초당 1,000건 | `browse_base_duration` |
| 여유 확인 | 1분 30초~2분 30초 | 조회 초당 2,000건 | `browse_double_duration` |

threshold는 상태 코드 200이 아닌 응답이 1% 미만인지다. 응답 시간은 판정하지 않고 기록한다.

요청은 첫 페이지(20개)를 받는다. 목록이 페이지로 나뉘기 전, 상품을 모두 돌려주던 때의 회차와는 응답 크기가 달라 응답 시간을 비교하지 않는다.
