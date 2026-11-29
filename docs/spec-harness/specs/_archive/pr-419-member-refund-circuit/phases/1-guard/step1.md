# Step 1 — refund-gateway-fault

## 목표

결제사 어댑터가 환불 결과(`PgRefundResult`)에 결제사가 제대로 답하지 못했는지(`gatewayFault`)를 싣는다. 다음 step의 서킷이 이 값으로 환불 호출 결과를 센다.

## 관련 문서

- `docs/spec-harness/specs/member-refund-circuit/spec.md` — FR-004
- `docs/spec-harness/specs/member-refund-circuit/scenarios.md` — SCN-006, SCN-007
- `docs/spec-harness/specs/member-refund-circuit/architecture.md` — "어댑터의 환불 결제사 실패 판정" 표
- `docs/adr/20261127-pr410-gateway-fault-decided-by-adapter.md` — 승인·이력 조회 결과에 같은 값을 실은 규칙
- `docs/conventions/exception.md` — 결제사 호출 결과 절(어댑터는 예외를 던지지 않고 결과 값으로 돌려준다)
- `docs/conventions/testing.md`
- `src/main/java/com/commerce/payment/application/port/dto/PgRefundResult.java`
- `src/main/java/com/commerce/payment/application/port/dto/PgApproveResult.java` — 같은 값을 이미 싣는 결과(생성 함수별로 고정하는 것과 넘겨받는 것)
- `src/main/java/com/commerce/payment/infrastructure/pg/naverpay/GatewayAdapter.java` — `refund`, `refundFailure`, `gatewayFault(exchange)`
- `src/test/java/com/commerce/payment/infrastructure/pg/naverpay/GatewayAdapterTest.java`

## 검증 대상

- SCN-006 결제사가 제대로 답하지 못한 환불 응답은 결제사 실패로 판정된다 (FR-004) — 연결 실패, 응답 없음, 응답을 읽다 실패, 500·503, 429, 본문 없는 2xx, 결과 코드 없는 2xx
- SCN-007 결과 코드를 읽은 환불 응답과 그 밖의 3xx·4xx는 결제사 실패로 판정되지 않는다 (FR-004) — 결과 코드가 있는 성공·거절(환불 가능 금액 초과 포함)·409, 본문 없는 409, 401, 403, 302

## 구현 지시

1. 위 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오가 적은 응답 종류를 그대로 쓰고, 각 응답에서 `gatewayFault`와 함께 지금의 갈래(`outcome`·`answered`·`reviewCode`)가 그대로인지도 확인한다.
2. `PgRefundResult`에 `gatewayFault`를 더한다. 한 값만 나오는 생성 함수(`succeeded`·`unsettled`·`terminalFailure`)는 false로 고정하고, 두 값이 섞이는 생성 함수(`unanswered`·`retryableFailure`)는 인자로 받는다. `PgApproveResult`와 같은 모양으로 맞춘다. 레코드 설명에 이 값이 서킷에만 쓰이고 환불 상태 판정에는 쓰이지 않는다는 것을 적는다.
3. `GatewayAdapter.refund`가 결과 코드를 읽지 못한 경로(전송 실패와 읽을 수 없는 본문)에서 `gatewayFault(exchange)`를 넘긴다. 결과 코드를 읽은 경로는 false다.
4. `PgRefundResult` 생성 함수를 부르는 다른 곳(테스트 포함)을 새 모양에 맞춘다.

## 주의사항

- 하지 마라: 환불 상태를 정하는 갈래(`outcome`·`answered`·`reviewCode`)를 바꾸는 것. 이유: 이 step은 서킷이 셀 값을 더할 뿐이고, 갈래가 바뀌면 이중환불 방지와 검토 대기 규칙이 흔들린다.
- 하지 마라: 결제사 실패 판정을 환불 쪽에 따로 만드는 것. 이유: 승인·이력 조회와 기준이 갈라져, 같은 응답을 호출 종류에 따라 다르게 센다.
- 하지 마라: 실제 결제사 응답 모양을 mock으로만 확인하고 넘기는 것. 이유: 결제사 어댑터를 고쳤으므로 `docs/conventions/testing.md` "task와 CI" 절대로 머지 전에 사람이 `./gradlew sandboxTest`를 돌린다. 이 step의 AC에는 넣지 않는다(외부 PG sandbox 자격증명이 필요하고 CI도 돌리지 않는다). PR 템플릿의 체크박스로 확인한다.
- 하지 마라: 시나리오·요구·완료 기준·ADR의 내부 식별자(`SCN-###`·`FR-###`·`SC-###`·`ADR-L#`)를 코드 주석·테스트 이름에 남기는 것. 이유: spec은 작업 후 아카이브되고 ADR 임시 번호는 Root Sync에서 사라져, 코드만 남았을 때 가리킬 곳이 없다. 근거가 필요하면 문장으로 적는다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest batchTest
```
