# API Spec: payment-approval-isolation

## `POST /payments/naverpay/approve`

요청·성공 응답은 바뀌지 않는다. 실패 응답이 하나 는다.

- `PAYMENT_PG_UNAVAILABLE` (503, 코드 값 `PAYMENT-503-1`): 결제사 실패가 이어져 결제사를 부르지 않았다. 문구는 "결제사와의 연결이 원활하지 않습니다. 잠시 후 다시 시도해 주세요"다. 결제는 그대로라 같은 `merchantPayKey`·`paymentId`로 다시 승인을 보낼 수 있다. 결제창 인증 뒤 10분이 지나면 결제사가 승인을 거절한다.

이미 성공·진행 중·결과 불명·종결된 결제의 승인은 이 응답을 받지 않고 지금과 같은 응답을 받는다.

결제 응답 코드 표에 같은 줄을 더한다.

| 코드 | HTTP | 의미 |
|---|---|---|
| `PAYMENT_PG_UNAVAILABLE` | 503 | 결제사 실패가 이어져 결제사를 부르지 않음. 결제는 그대로이며 잠시 후 같은 승인을 다시 보내면 된다 |
