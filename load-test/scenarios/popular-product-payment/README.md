# 인기 상품 주문 + 결제

인기 상품이 열리자마자 주문이 몰릴 때, 주문에 성공한 회원이 곧바로 결제까지 가면 주문·결제·상품 조회가 어떻게 응답하는지 측정한다. 주문만 보는 `popular-product-order`의 품절 모드와 같은 속도·재고로 보내, 결제가 섞이면 얼마나 빠듯해지는지 비교한다. 결제사는 가짜 결제사(`load-test/fake-pg/`)다.

```bash
load-test/run.sh popular-product-payment
```

- 시드·재고 대조·주문 흐름은 `popular-product-order`와 같다. `seed.sql`·`verify.sql`은 그 시나리오의 파일을 가리키는 링크이고, 주문 흐름은 `lib/popular-order.js`에 있다.
- `defaults.env`가 `SOLD_OUT=1`을 기본으로 줘서 품절 모드로 돈다. 인기 상품 재고는 9,000개다.
- 주문에 성공하면 결제 시작 → 승인 → 주문 조회까지 간다(`lib/payment.js`). 결제창 인증 시간은 넣지 않아, 승인이 가장 촘촘하게 몰리는 경우다.

| 구간 | 시간 | 요청 | 보는 metric |
|---|---|---|---|
| 워밍업 | 0~30초 | 조회 초당 50건, 워밍업 상품 주문(+결제) 초당 5건 | 보지 않는다 |
| 기준 | 30초~1분 30초 | 인기 상품 주문 초당 300건 + 조회 초당 1,000건 | `order_base_duration`, `sold_out_base_duration`, `payment_start_base_duration`, `payment_approve_base_duration`, `order_get_base_duration`, `paid_flow_base_duration`, `browse_base_duration` |
| 여유 확인 | 1분 30초~2분 30초 | 인기 상품 주문 초당 600건 + 조회 초당 2,000건 | 위 metric의 `base`를 `double`로 바꾼 것 |

`paid_flow`는 주문을 보낸 때부터 결제 뒤 주문 조회까지 걸린 시간이고, 주문에 성공한 흐름만 센다.

```bash
python3 load-test/slice.py <회차> --split-metric sold_out_base_duration
```

---

## 결제사가 느릴 때

가짜 결제사의 장애 설정을 `-e`로 준다. 설정 목록은 `load-test/fake-pg/README.md`의 "장애 넣기"에 있다.

```bash
load-test/run.sh popular-product-payment -e FAKE_PG_APPROVE_DELAY_MS=100 -e FAKE_PG_APPROVE_DELAY_MAX_MS=3000 \
  -e FAKE_PG_APPROVE_HANG_RATE=0.02 -e FAKE_PG_APPROVE_HANG_MS=12000
```

---

## 대조

`verify.sql`이 재고를(`popular-product-order` README의 "재고 대조"), `after.sh`가 환불이 다 나가기를 기다린 뒤 가짜 결제사 기록과 DB를(`load-test/fake-pg/README.md`의 "측정 뒤 확인"·"대조") 대조한다.
