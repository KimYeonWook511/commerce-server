# API Spec: toss-payment

> 형태는 `upstream/openapi.yaml`, 뜻은 `upstream/contract.md`가 정본이다. 이 문서는 지금 서버와 달라지는 것만 적는다.

---

## 엔드포인트

| 동작 | 지금 | 바뀐 뒤 |
| --- | --- | --- |
| 결제 시작 | `POST /payments`. 응답에 네이버페이 결제창 값 | 응답 `data`는 아래 `Payment`의 필드에 `amount`(시도에 저장된 금액)를 더한 것 |
| 승인 요청 | `POST /payments/naverpay/approve`. 확정된 승인만 200, 나머지는 오류 | `POST /payments/{paymentNumber}/approve`, 본문 `paymentKey`(1~200자)·`amount`(양의 정수). 시도의 지금 상태를 200으로, 계약 오류 표의 거부만 오류로 |
| 결제 상태 조회 | 없다 | `GET /payments/{paymentNumber}` |
| 네이버페이 복귀 | `GET /payments/naverpay/return` | 지운다. 인증 예외 목록에서 빠져 로그인하지 않은 호출은 `UNAUTHORIZED`다. 로그인한 호출의 응답 코드는 없는 경로에 대한 공통 처리를 따르고, 네이버페이 처리나 결제사 호출에는 닿지 않는다 |

응답 `data`(`Payment`): `paymentNumber`, `status`(`READY`·`PENDING`·`SUCCEEDED`·`FAILED`·`REJECTED`·`EXPIRED`), FAILED이고 거절 사유가 있으면 `failureReason`, REJECTED면 `refundAmount`(돌려줄 금액). 없는 필드는 내보내지 않는다.

결제 번호 경로 값이 6~64자, `[A-Za-z0-9_=-]` 형식이 아니면 `PAYMENT_NOT_FOUND`다. 결제 시작의 `Idempotency-Key` 헤더가 없거나 1~64자가 아니면 `INVALID_REQUEST`다. 결제 시작의 `provider`가 없으면 `INVALID_REQUEST`, `TOSSPAYMENTS`가 아니면 `PAYMENT_PG_NOT_SUPPORTED`다.

주문 목록·상세의 결제 상태는 결제 상태 조회와 같은 값을 낸다. 결제할 수 없는 주문에 남은 결제 대기는 `READY`가 아니라 `EXPIRED`다.

## 오류 코드

| 지금 코드 | 바뀐 뒤 | 범위 |
| --- | --- | --- |
| `COMMON-400` | `INVALID_REQUEST` | 모든 API |
| `AUTH-401`, 인증 필터가 막은 호출의 `AUTH-401-2`·`AUTH-401-3`·`AUTH-401-4` | `UNAUTHORIZED` | 모든 API. 로그인·토큰 재발급 API 자체가 내는 `AUTH-401-1`·`AUTH-401-3`·`AUTH-401-5`는 그대로 |
| `AUTH-403` | `FORBIDDEN` | 모든 API |
| `COMMON-500`, `COMMON-500-*` 등 서버 오류 | `INTERNAL_ERROR` | 모든 API. 원인은 로그에서 가른다 |
| `PAYMENT-*` | 계약 오류 표의 이름 | 결제 API |
| 결제 시작의 주문 없음·결제 완료·결제 불가 | `ORDER_NOT_FOUND`, `ORDER_ALREADY_PAID`, `ORDER_NOT_PAYABLE` | 결제 API |

`INVALID_REQUEST`의 `data`는 필드별 사유이고, 그 밖의 오류 `data`는 `null`이다.

공통 코드 이름이 바뀌면 주문·장바구니·회원 API의 응답 코드도 바뀐다. 웹이 옛 코드 문자열을 비교하고 있으면 함께 바꿔야 한다.
