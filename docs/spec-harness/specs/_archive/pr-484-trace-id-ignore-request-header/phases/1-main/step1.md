# Step 1 — trace-id-filter-ignore-header

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

`TraceIdFilter`가 요청의 `X-Trace-Id` 헤더를 읽지 않고 요청마다 새 UUID를 traceId로 만들게 하고, 보낸 값을 다시 쓴다고 확인하던 테스트를 보낸 값을 무시한다고 확인하게 바꾼다.

## 관련 문서

- `docs/spec-harness/specs/trace-id-ignore-request-header/spec.md` — 요구사항과 범위
- `docs/spec-harness/specs/trace-id-ignore-request-header/scenarios.md` — 이 step이 테스트로 옮길 시나리오와 값
- `docs/spec-harness/specs/trace-id-ignore-request-header/plan.md` — "구조 결정"
- `docs/conventions/logging.md` — "MDC" 절의 정리 규칙
- `docs/conventions/testing.md` — 테스트 작성 규칙
- `src/main/java/com/commerce/common/log/filter/TraceIdFilter.java`, `src/main/java/com/commerce/common/log/LogContext.java`
- `src/test/java/com/commerce/common/log/filter/TraceIdFilterTest.java`, `src/test/java/com/commerce/common/log/filter/TraceIdFilterIntegrationTest.java`

## 검증 대상

- SCN-001 형식에 맞는 `X-Trace-Id`를 보내도 서버가 만든 값을 쓴다 (FR-001, FR-002, SC-001)
- SCN-002 같은 `X-Trace-Id`로 두 번 보내면 traceId가 다르다 (FR-001, SC-002)
- SCN-003 `X-Trace-Id` 없이 보내면 새 UUID를 응답 헤더에 싣는다 (FR-001, FR-002)
- SCN-004 형식에 맞지 않는 `X-Trace-Id`도 응답에 돌아가지 않는다 (FR-001, FR-002)
- SCN-005 아웃박스와 Kafka로 이어지는 traceId 전파가 그대로다 (FR-003, SC-003)

## 구현 지시

1. 먼저 위 검증 대상의 시나리오를 테스트로 옮긴다. `scenarios.md`에 적힌 값(`existing-trace-123`, `<script>alert(1)</script>`, `a`를 65번 이은 문자열, UUID 정규식)을 그대로 쓴다.
   - SCN-001: 필터 단위 테스트에서는 응답 헤더가 보낸 값이 아닌 UUID이고 요청 처리 중 MDC의 traceId가 응답 헤더 값과 같은지, MockMvc 테스트에서는 응답 헤더가 보낸 값이 아닌 UUID인지 확인한다. 보낸 값이 그대로 돌아온다고 확인하던 기존 테스트는 이것으로 바꾼다.
   - SCN-002: 같은 `X-Trace-Id`를 실은 요청 두 개를 보내 두 응답 헤더가 모두 UUID이고 서로 다른지 확인한다.
   - SCN-003·SCN-004: 기존 테스트가 이미 확인하면 그대로 둔다.
2. `TraceIdFilter.doFilterInternal`이 요청 헤더를 읽지 않고 traceId를 `UUID.randomUUID().toString()`으로만 만들게 한다. MDC에 넣기, 응답 헤더에 싣기, `finally`의 `LogContext.clear()`는 그대로 둔다.
3. SCN-005는 아웃박스 생성·relay 단위 테스트와 Kafka traceId 전파 통합 테스트를 고치지 않고 돌려 확인한다.

## 주의사항

- 하지 마라: `LogContext.isValidTraceId`나 `LogContext.TRACE_ID_HEADER`를 지우거나 바꾸기. 이유: Kafka 인터셉터와 아웃박스 생성·relay가 쓴다.
- 하지 마라: 요청에 실려 온 `X-Trace-Id` 값을 로그나 MDC의 다른 키에 남기기. 이유: 밖에서 정한 값으로 로그를 섞는 문제가 그 키로 옮겨 간다.
- 하지 마라: 아웃박스·Kafka traceId 전파 코드와 그 테스트, 필터 순서(`TraceIdFilterConfig`) 고치기. 이유: 이 작업의 범위 밖이고, 전파 테스트를 고치지 않고 통과하는 것이 완료 기준이다.
- 하지 마라: 테스트 이름·주석에 SCN·FR 같은 spec 식별자 넣기. 이유: spec은 작업 뒤 보관되고 코드만 남는다.

## Acceptance Criteria

```bash
./gradlew test --tests 'com.commerce.common.log.*' --tests 'com.commerce.outbox.stock.application.*' --tests 'com.commerce.architecture.ArchitectureRulesTest'
./gradlew integrationTest --tests 'com.commerce.common.log.kafka.TraceIdKafkaPropagationIntegrationTest'
# expect: 1
grep -q 'getHeader' src/main/java/com/commerce/common/log/filter/TraceIdFilter.java
```
