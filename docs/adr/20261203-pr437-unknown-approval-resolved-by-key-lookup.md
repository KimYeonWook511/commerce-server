# 결과를 모르는 승인은 결제 키 조회로만 확정하고, 토스 멱등키는 결제 번호로 둔다

- Status: superseded by [20261212-pr454-unknown-refund-lookup-first](20261212-pr454-unknown-refund-lookup-first.md)
- Date: 2026-12-03
- 대체 설명: 결제사 port에 환불 취소와 그 취소의 조회가 더해져 승인·결제 키 조회 둘만이 아니다.

## Context

- 기능 spec은 결과를 모르는 결제를 다시 확인할 때 승인을 다시 부르지 않는다고 정했다.
- 토스에서 같은 `Idempotency-Key`로 승인을 다시 보내면 같은 응답이 왔다(`docs/payment-gateway/toss-sandbox.md` '보낸 값에 따라').
- 이 결정은 이력 조회와 승인 재요청에 기댄 두 결정을 대체한다. PR#220의 "결과 불명 → UNKNOWN 보존 원칙을 AlreadyComplete history 재확인·cancel 경로로 확장한다"와 PR#305의 "결제 대사는 빈 이력으로 실패를 확정하지 않고 승인을 다시 불러 확정한다"다. 남는 결정은 아래에 옮긴다.

### 검토한 안

- 결과를 모르면 같은 멱등키로 승인을 다시 보낸다: 기능 spec과 다르다.
- 결제 번호로 조회한다: 테스트 키로는 승인된 결제도 결제 번호 조회가 404였다.
- 승인마다 새 멱등키를 만든다: 승인을 한 번만 보내므로 시도마다 하나면 되고, 키를 담을 컬럼이 더 생긴다.

## Decision

- 다시 확인은 `GET /v1/payments/{paymentKey}` 하나다. port는 승인(`approve(Payment, int)`)과 결제 키 조회(`lookup(String pgPaymentKey, PgCallSource)`) 둘이다. 대사 배치도 승인을 다시 보내지 않는다.
- 결과를 모르는 승인 요청은 그 자리의 다시 확인으로 끝나지 않으면 시도를 확인 중으로 두고 200 PENDING으로 답한다. 계약에서 `PAYMENT_RESULT_PENDING`은 결제 시작의 코드다.
- **응답을 못 받은 그 자리에서는 여전히 부르지 않는다.** 결제사가 답하지 않은 승인 요청에서는 그 자리의 결제 키 조회를 하지 않고 대사에 맡긴다.
- **결제 키 조회가 "그 결제가 없다"와 "답을 받지 못했다"를 갈라야 한다.** 인증 실패·잘못된 요청처럼 답을 받지 못한 것은 우리 쪽 문제일 수 있으므로 확정하지 않고 확인 중으로 남긴다.
- 승인 요청에 `Idempotency-Key: <결제 번호>`를 싣는다. HTTP 클라이언트는 POST를 저절로 다시 보내지 않는 `JdkClientHttpRequestFactory`를 쓴다.

### 근거

- 승인이 한 번만 나가면 결제사 쪽 결제와 우리 시도가 일대일이라, 조회 한 번으로 결과가 정해진다.
- 결제 번호는 시도마다 다르고 이미 저장돼 있어, 전송 중 같은 요청이 두 번 닿아도 토스가 하나로 받는다.

## Consequences

- `attempt_seq` 컬럼과 시도 번호를 올리는 코드가 사라진다.
- JDK `HttpURLConnection`은 끊긴 keep-alive 연결에서 POST를 다시 보낼 수 있어 결제사 호출에 쓰지 않는다.
