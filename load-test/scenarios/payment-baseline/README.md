# 결제 흐름 기준 측정

결제사가 정상으로 답할 때, 결제까지 마치는 주문 흐름이 트래픽 가정(`load-test/README.md`의 "트래픽 가정")의 속도에서 어떻게 응답하는지 측정한다. 개선 전후를 비교할 기준치다. 결제사는 가짜 결제사(`load-test/fake-pg/`)다.

```bash
load-test/run.sh payment-baseline
```

한 흐름은 아래 순서로 API를 부른다. 앞 단계가 정상 응답이 아니면 그 흐름은 멈춘다.

1. 장바구니 담기 `POST /cart/items`
2. 주문 `POST /orders`
3. 결제 시작 `POST /payments`
4. 결제창 인증은 건너뛰고, 결제 번호를 k6가 만든다(`load-test/fake-pg/README.md`의 "결제 번호")
5. 승인 `POST /payments/naverpay/approve`
6. 주문 조회 `GET /orders/{orderId}`
7. 열 번째 흐름마다 취소 `POST /orders/{orderId}/cancel`(전액 환불)

회원 3,000명을 준비 단계에서 가입시키고 돌아가며 쓴다. 가입은 비밀번호 해시 계산이 무거워, 흐름마다 가입하면 결제가 아니라 가입 속도를 측정하게 된다. 주문은 조회용 상품 100개에 고르게 나눈다. 인기 상품 하나에 주문이 몰릴 때의 재고 잠금 경합은 `popular-product-order`가 측정한다. `seed.sql`은 측정 동안 품절이 나지 않게 상품 재고를 올린다.

| 구간 | 시간 | 요청 | 보는 metric |
|---|---|---|---|
| 워밍업 | 0~30초 | 흐름 초당 5건 | 보지 않는다 |
| 기준 | 30초~1분 30초 | 흐름 초당 100건 | `<단계>_base_duration` |
| 여유 확인 | 1분 30초~2분 30초 | 흐름 초당 200건 | `<단계>_double_duration` |

단계 이름은 `cart_add`·`order_create`·`payment_start`·`payment_approve`·`order_get`·`order_cancel`이고, 흐름 전체는 `flow`다.

threshold는 정상 응답(장바구니 담기·주문은 201, 나머지는 200)이 아닌 응답이 1% 미만인지다. 응답 시간은 판정하지 않고 기록한다.

개발용 맥에서는 기준(초당 100흐름)을 버티고, 여유 확인(초당 200흐름)에서는 커넥션 풀 기본값(10개)에 막혀 초당 약 180흐름에서 줄이 쌓인다. 원인과 흐름 한 건이 쓰는 DB·CPU는 `load-test/results/2026-11-25-payment-baseline.md`에 있다.

---

## 대조

`after.sh`가 환불이 다 나가기를 기다린 뒤 가짜 결제사 기록과 DB를 대조한다(`load-test/fake-pg/README.md`의 "측정 뒤 확인"). 무엇을 대조하는지와 장애를 넣었을 때 판정이 어떻게 바뀌는지는 `load-test/fake-pg/README.md`의 "대조"에 있다.
