# Step 2 — gateway-fault-classification

## 목표

결제사 어댑터가 승인·이력 조회 결과에 "결제사가 제대로 답하지 못했나"(`gatewayFault`)를 실어 준다. 서킷은 이 값만 보고 실패를 센다.

## 관련 문서

- `docs/spec-harness/specs/payment-approval-isolation/spec.md` — FR-002(실패로 세는 것과 세지 않는 것)
- `docs/spec-harness/specs/payment-approval-isolation/scenarios.md`
- `docs/spec-harness/specs/payment-approval-isolation/architecture.md` — "`gatewayFault` 판정 (어댑터)" 표
- `docs/spec-harness/specs/payment-approval-isolation/adr.md` — ADR-L2
- `docs/adr/20260816-pr305-pg-response-four-outcomes-transport-first.md` — 어댑터가 결제사 응답을 결과 넷으로 나누는 규칙
- `docs/adr/20260816-pr305-pg-adapter-boundary-and-read-timeout.md` — 어댑터는 예외를 던지지 않는다
- `src/main/java/com/commerce/payment/application/port/dto/PgApproveResult.java`, `PgHistoryResult.java`
- `src/main/java/com/commerce/payment/infrastructure/pg/naverpay/GatewayAdapter.java`

## 검증 대상

어댑터 수준에서 응답 종류마다 `gatewayFault`가 맞는지 확인한다. 그 값이 서킷에 세어지는 것은 step 3이 승인 흐름에서 확인한다.

- SCN-011 결제사가 제대로 답하지 못한 결과는 실패로 센다 (FR-002) — 연결 실패, 읽기 제한 시간 초과, HTTP 500, HTTP 503, HTTP 429(본문과 상관없이), 결과 코드를 읽지 못한 HTTP 2xx 본문이 각각 true. 429를 뺀 4xx와 3xx는 본문 유무와 상관없이 false
- SCN-012 결제사 승인 거절과 우리 설정 문제는 실패로 세지 않는다 (FR-002) — 카드 거절, 잔액 부족, 점검 중, `TimeExpired`, HTTP 401, HTTP 403, 본문 없는 HTTP 409, 본문을 읽을 수 없는 HTTP 409, 성공 결과 코드에 상세가 빈 응답, HTTP 3xx가 각각 false이고, 결과 값의 나머지(`PgOutcome` 등)는 지금과 같다
- SCN-013 읽기 제한 시간 안에 온 느린 성공은 실패로 세지 않는다 (FR-002) — 제한 시간 안에 온 성공 응답이 false
- SCN-011·SCN-012를 이력 조회 응답에도 적용한다: 위 기준을 이력 조회 응답에도 적용하고, 여러 페이지 중 한 페이지라도 true에 해당하면 결과가 true다. 목록이 비었거나 페이지 상한을 넘으면 false다 (FR-005, FR-002)

## 구현 지시

1. 위 경우들을 `GatewayAdapter` 테스트로 옮기는 것부터 시작한다. 기존 테스트가 가짜 응답을 만드는 방식을 그대로 쓴다.
2. `PgApproveResult`와 `PgHistoryResult`에 `gatewayFault`(boolean)를 둔다. 판정표로 한 값만 나오는 factory는 값을 안에서 false로 고정한다: `PgApproveResult.succeeded`·`approvalWindowClosed`·`unsettled`·`terminalFailure`, `PgHistoryResult.succeeded`. 같은 갈래에 두 값이 섞이는 factory(`unanswered`, `retryableFailure`, `PgHistoryResult.failed`)만 어댑터가 판정표대로 정한 값을 인자로 받는다. `retryableFailure`는 결과 코드를 읽었으면(answered=true) 판정표상 늘 false이므로 그때는 값을 안에서 false로 고정하고, answered=false일 때만 넘긴 값을 쓴다. 예를 들어 `unanswered`에는 5xx(true)와 본문 없는 409(false)가 함께 오고, `retryableFailure`에는 연결 실패·429(true)와 401·403·점검 코드(false)가 함께 온다. 결과 값을 mock 응답으로 만드는 기존 테스트는 이에 맞춰 고친다.
3. `GatewayAdapter`가 결제사 응답을 결과 값으로 바꾸는 자리에서 `architecture.md`의 표대로 값을 정한다. 표는 위에서부터 처음 맞는 줄을 쓴다. 전송 실패 유형과 HTTP 상태를 이미 아는 자리에서 정하고, application으로 그 정보를 넘기지 않는다.

## 주의사항

- 하지 마라: application 코드가 `PgCallRecord`의 `PgErrorType`·`httpStatus`를 읽어 실패를 가르는 것. 이유: 그 값은 사후 추적용으로 "판정에 쓰지 않는다"고 정해져 있고, 결제사 HTTP 규칙이 application으로 새어 나온다(ADR-L2).
- 하지 마라: `PgOutcome`으로 실패를 가르는 것. 이유: "모른다"에 응답 없음(세야 함)과 본문 없는 409(세면 안 됨)가 함께 있어 구분되지 않는다.
- 하지 마라: 어댑터가 예외를 던지게 바꾸는 것. 이유: 어댑터는 결과 값으로만 돌려준다는 결정이 있다.
- 하지 마라: 기존 `PgOutcome` 판정이나 결제 상태 결과를 바꾸는 것. 이유: 이 step은 필드 하나를 더할 뿐이다.
- 하지 마라: 기존 factory 모양을 유지하려고 `gatewayFault`를 false로 채우는 overload를 남기는 것. 이유: 어댑터의 응답 없음 경로가 그 overload를 쓰면 결제사가 멈춰도 서킷이 실패를 세지 않아 열리지 않는다.
- 하지 마라: 시나리오 식별자를 테스트 이름·주석에 남기는 것. 이유: spec은 작업 후 아카이브되고 코드만 남는다.

## Acceptance Criteria

```bash
./gradlew test
```
