# Step 4 — unavailable-error-logging

## 목표

`GlobalExceptionHandler`가 커스텀 예외 중 503(`UNAVAILABLE`)은 ERROR로 남기지 않는다. 나머지 5xx는 지금처럼 남긴다. 로그·예외 컨벤션 문서를 같은 기준으로 고친다.

## 관련 문서

- `docs/spec-harness/specs/payment-approval-isolation/spec.md` — FR-009
- `docs/spec-harness/specs/payment-approval-isolation/scenarios.md`
- `docs/spec-harness/specs/payment-approval-isolation/adr.md` — ADR-L3
- `docs/conventions/logging.md` — 레벨 기준, 3장 레이어별 로그 정책 표, 예외 로깅 표
- `docs/conventions/exception.md` — "Redis 캐시 장애"의 로그 절, "결제 결과 UNKNOWN"의 표시 절, "승인 재요청 응답" 표
- `docs/adr/20260712-pr288-infra-unavailable-503.md` — 이번에 로그 분담이 바뀌는 결정
- `src/main/java/com/commerce/common/exception/GlobalExceptionHandler.java`
- `src/test/java/com/commerce/common/exception/GlobalExceptionHandlerTest.java`

## 검증 대상

- SCN-019 503 응답은 ERROR 로그를 남기지 않고 그 밖의 5xx는 지금처럼 남긴다 (FR-009) — `PAYMENT-503-1`과 `AUTH-503-1` 둘 다

## 구현 지시

1. 위 시나리오를 `GlobalExceptionHandler` 테스트로 옮기는 것부터 시작한다. 응답 상태와 본문이 지금과 같은지도 함께 본다.
2. 커스텀 예외 처리에서 ERROR 로그 조건을 "5xx"에서 "5xx이고 분류가 `UNAVAILABLE`이 아님"으로 바꾼다.
3. `docs/conventions/logging.md`를 고친다. 규칙 본문은 3장 레이어별 로그 정책 표의 Infrastructure 칸 한 곳에 적는다. 본문 내용은 셋이다. 예외 처리기는 503을 ERROR로 남기지 않고 무엇이 죽었는지는 그것을 알아챈 자리가 WARN으로 남긴다. 이 WARN은 장애 동안 요청마다 같은 원인이라 stack trace 없이 예외 메시지만 싣는다. 외부 연결을 막는 장치(서킷)의 상태 전환은 열림 WARN, 반열림·닫힘 INFO다. 나머지 절(핵심 원칙 요약의 레벨·포맷·레이어 책임 줄, 2장 레벨 기준, 처리 위치 절의 "Application·Adapter는 직접 로그를 남기지 않는다. 예외는 둘이다", 예외 로깅 표)에는 이 본문을 가리키는 짧은 예외 문구만 더한다. 고칠 절의 목록은 spec.md 범위와 같다.
4. `docs/conventions/exception.md`를 같은 기준으로 고친다. "Redis 캐시 장애"의 로그 절은 잡지 않는 503을 알아챈 adapter가 WARN으로 남기고 끝단 핸들러는 남기지 않는다고 고치되, 규칙 자체는 `logging.md` 3장 표를 가리키게 하고 같은 절의 도식(`log.error`)도 맞춘다. "결제 결과 UNKNOWN"의 표시 절에 이력 조회를 서킷이 막으면 이력을 읽지 않고 UNKNOWN으로 남긴다는 경우를 더하고, 같은 문서에서 이력을 읽을지 가르는 다른 문장("결제사 호출 결과" 절의 "답을 받았는지 여부로 이력을 읽을지")도 그 절을 가리키게 맞춘다. "승인 재요청 응답" 표의 '아직 부르지 않음' 줄을 '서킷이 허락하면 결제사에 승인을 요청하고, 거절하면 `PAYMENT_PG_UNAVAILABLE`(503)'로 고친다.
5. 고친 컨벤션 문서는 저장소의 `doc-review` skill 기준(처음 읽는 사람이 바로 이해하는가)으로 다시 읽는다.

## 주의사항

- 하지 마라: 오류 코드마다 "로그 빼기" 표시를 다는 것. 이유: 기준을 분류 하나로 정했다(ADR-L3). 코드마다 표시하면 새 503 코드를 더할 때 빠뜨린다.
- 하지 마라: 502(`UPSTREAM_ERROR`) 등 503이 아닌 5xx의 ERROR 로그를 빼는 것. 이유: 이번에 정한 것은 "503은 코드가 일부러 던지는 예상된 상황"이라는 판단뿐이다.
- 하지 마라: `docs/adr/`의 기존 ADR 파일을 이 step에서 고치는 것. 이유: 옛 ADR의 Status 갱신은 Root Sync 단계가 한다.
- 하지 마라: 커스텀 예외가 아닌 예상 못 한 예외(500으로 바뀌는 것)의 ERROR 로그를 건드리는 것. 이유: 버그를 추적하는 로그다.
- 하지 마라: 응답 상태나 본문을 바꾸는 것. 이유: 로그만 바뀌는 변경이다.
- 하지 마라: 시나리오 식별자를 테스트 이름·주석에 남기는 것. 이유: spec은 작업 후 아카이브되고 코드만 남는다.

## Acceptance Criteria

```bash
./gradlew test
```
