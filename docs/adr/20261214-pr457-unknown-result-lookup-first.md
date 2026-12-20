# 결과를 모르는 환불과 승인은 다시 보내기 전에 매번 결제를 조회한다

- Status: superseded by [20261220-pr481-unknown-result-lookup-first](20261220-pr481-unknown-result-lookup-first.md)
- Date: 2026-12-14
- 대체 설명: 결제사 port 승인의 금액 인자가 long이 됐다.

## Context

- 이 ADR은 "결과를 모르는 환불은 다시 보내기 전에 매번 결제를 조회한다"(PR#454)를 대체한다. 그 결정은 결과를 모르는 승인을 조회로만 확정하고 다시 보내지 않았는데, 그러면 결제사에 닿지 못한 승인이 모두 실패로 끝난다. 환불에 관한 결정은 바뀌지 않아 아래에 옮긴다.
- 토스는 같은 키에 첫 답을 돌려주지만, 그 보장은 처음 쓴 날부터 15일뿐이고 오류 답도 그 키의 답으로 남는다.

## Decision

### 환불

- 환불 대사는 `UNKNOWN`과 보낸 지 90초가 지난 `IN_PROGRESS`를 차례마다 먼저 조회한다. 이 환불의 취소가 있으면 완료로 하고, 없을 때만 같은 키나 새 키로 보낸다.
- 결제사 port는 승인(`approve(Payment, int, PgCallSource)`), 결제 키 조회(`lookup(String pgPaymentKey, PgCallSource)`), 환불 취소(`cancel(PgCancelRequest, PgCallSource)`), 이 환불의 취소 조회(`findRefundCancel(String pgPaymentKey, String refundKey, long refundAmount, PgCallSource)`) 넷이다.

### 승인

- 결과를 모르는 승인은 먼저 결제 키로 조회해 확정한다. 조회한 답이 승인 전이면 대사가 승인을 다시 보내 그 답으로도 확정한다("확인 중인 시도는 조회 답이 승인 전이면 대사가 승인 요청부터 10분까지 같은 멱등키로 승인을 다시 보낸다", PR#457). 회원의 승인 요청 안에서는 다시 보내지 않는다.
- 토스 멱등키는 결제 번호로 둔다.
- 다시 확인은 `GET /v1/payments/{paymentKey}` 하나다.
- 결과를 모르는 승인 요청은 그 자리의 다시 확인으로 끝나지 않으면 시도를 확인 중으로 두고 200 PENDING으로 답한다.
- **응답을 못 받은 그 자리에서는 여전히 부르지 않는다.** 결제사가 답하지 않은 승인 요청에서는 그 자리의 결제 키 조회를 하지 않고 대사에 맡긴다.
- **결제 키 조회가 "그 결제가 없다"와 "답을 받지 못했다"를 갈라야 한다.** 인증 실패·잘못된 요청처럼 답을 받지 못한 것은 우리 쪽 문제일 수 있으므로 확정하지 않고 확인 중으로 남긴다.
- 승인 요청에 `Idempotency-Key: <결제 번호>`를 싣는다. HTTP 클라이언트는 POST를 저절로 다시 보내지 않는 `JdkClientHttpRequestFactory`를 쓴다.
- JDK `HttpURLConnection`은 끊긴 keep-alive 연결에서 POST를 다시 보낼 수 있어 결제사 호출에 쓰지 않는다.

### 근거

- 조회는 돈을 움직이지 않고, 이미 성립한 취소를 다시 보내는 길을 키 보장 기간과 상관없이 막는다. 다음 행동 판정도 `RefundRecheckPolicy` 하나에 모인다.

## Consequences

- 결과를 모르는 환불 하나에 차례마다 조회 한 번이 더 나간다.
