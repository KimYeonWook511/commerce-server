# 인기 상품 주문

트래픽 가정(`load-test/README.md`의 "트래픽 가정")의 주문·조회 속도에서, 인기 상품 하나에 주문이 몰릴 때 주문과 상품 조회가 어떻게 응답하는지 측정한다.

```bash
load-test/run.sh popular-product-order
```

`seed.sql`은 공통 시드 다음에 워밍업 상품과 인기 상품을 넣는다. k6는 준비 단계에서 회원 1,000명을 가입시키고, 회원들이 돌아가며 주문한다. 기본은 측정 동안 품절되지 않도록 재고를 넉넉히 넣는다.

| 구간 | 시간 | 요청 | 보는 metric |
|---|---|---|---|
| 워밍업 | 0~30초 | 조회 초당 50건, 워밍업 상품 주문 초당 5건 | 보지 않는다 |
| 기준 | 30초~1분 30초 | 인기 상품 주문 초당 300건 + 조회 초당 1,000건 | `order_base_duration`, `browse_base_duration` |
| 여유 확인 | 1분 30초~2분 30초 | 인기 상품 주문 초당 600건 + 조회 초당 2,000건 | `order_double_duration`, `browse_double_duration` |

조회 속도와 조회 metric이 상품 목록 조회 측정과 같아서, 두 결과의 조회 응답 시간을 비교하면 주문 때문에 조회가 얼마나 느려졌는지 알 수 있다.

---

## 품절 측정

```bash
load-test/run.sh popular-product-order -e SOLD_OUT=1
python3 load-test/slice.py <회차> --split-metric sold_out_base_duration
```

`SOLD_OUT=1`이면 시드가 인기 상품 재고를 9,000으로 넣어 기준 구간 도중에 품절되고, 그 뒤 주문은 재고 부족 409(`STOCK-409`)를 받는다. 이 409는 정상 응답으로 세고, 응답 시간은 `sold_out_base_duration`·`sold_out_double_duration`에 따로 나온다. `--split-metric sold_out_base_duration`은 기준 구간을 품절 응답을 받은 첫 요청의 시각에서 나눠 품절 전후를 따로 보여 준다.

다른 초기 재고로 측정하려면 `-e INITIAL_STOCK=<수량>`을 준다.

---

## 재고 대조

`run.sh`가 k6 직후 `verify.sql`을 실행한다. 결제 안 된 주문은 60분 뒤 만료 배치가 재고를 되돌리므로 늦으면 대조가 어긋난다.

| 결과 열 | 뜻 | 맞아야 하는 값 |
|---|---|---|
| `sold_within_initial` | 팔린 수량이 초기 재고를 넘지 않았나 | 1 |
| `remaining_not_negative` | 남은 재고가 0 이상인가 | 1 |
| `stock_balanced` | 팔린 수량 + 남은 재고 = 초기 재고인가 | 1 |
| `not_init_orders` | 결제 대기(`INIT`)가 아닌 주문 수. 0이 아니면 만료 배치가 이미 돌아 재고를 되돌린 것이라 대조를 믿을 수 없다 | 0 |
| `success_orders` | 성공한 주문 수 | k6 요약의 `order_success`와 같은 값. 품절 측정은 초기 재고와 같은 값 |
| `remaining_stock` | 남은 재고 | 품절 측정은 0 |
