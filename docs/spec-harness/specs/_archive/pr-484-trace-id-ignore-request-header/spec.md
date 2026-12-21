# 내부 spec: trace-id-ignore-request-header

> 이 저장소 안의 작업 하나를 정하는 내부 spec이다(제품 PRD가 아니다).
> 이 spec이 *무엇을·왜* 하는지를 확정하는 정본이고, 작업 종료 후 동결한다.
>
> 작업이 끝나면 Archive 단계가 이 문서를 `_archive`로 옮겨 같은 PR에 커밋한다.

- 상태: Draft
- 입력(이 spec의 출처): GitHub 이슈 #139 "외부 요청에는 항상 새 traceId를 발급한다"와 그 댓글, 인터뷰 기록(`interview.md`)
- 변경 포인터: 없음

---

## 배경 (왜) *(필수)*

- `TraceIdFilter`는 요청의 `X-Trace-Id` 헤더가 형식(`^[A-Za-z0-9_-]{1,64}$`)에 맞으면 그 값을 그 요청의 traceId로 쓴다.
- 서버 앞에는 traceId를 만들어 넘겨주는 프록시·게이트웨이가 없어, 이 헤더는 누구나 정해 보낼 수 있다. 누가 `X-Trace-Id: abc`를 달아 요청을 여러 번 보내면 모든 요청의 로그에 `traceId=abc`가 남아 traceId로 찾아도 요청을 가를 수 없다. 이 값은 아웃박스와 Kafka 메시지까지 이어져 재고 복구 로그도 섞인다.
- `docs/architecture.md`는 이미 "모든 요청에 UUID traceId 발급"이라고 적고 있어 코드와 다르다.

## 사용자 시나리오 & 테스트 *(필수)*

### 시나리오 1 — 요청 헤더로 traceId를 정할 수 없다 (우선순위: P1)

밖에서 보낸 `X-Trace-Id` 값과 상관없이 서버는 요청마다 새 traceId를 만들고, 그 요청의 로그·응답 헤더·이어지는 아웃박스와 Kafka 메시지에 그 값을 쓴다.

**인수 시나리오(Given/When/Then)**:

1. **Given** 형식에 맞는 `X-Trace-Id`를 실은 요청, **When** 서버가 처리한다, **Then** 응답 헤더와 그 요청 처리 중의 traceId는 보낸 값이 아니라 서버가 새로 만든 UUID다.
2. **Given** 같은 `X-Trace-Id`를 실은 요청 두 개, **When** 차례로 보낸다, **Then** 두 응답의 traceId가 서로 다르다.
3. **Given** `X-Trace-Id`가 없는 요청, **When** 서버가 처리한다, **Then** 지금처럼 새 UUID를 만들어 응답 헤더에 싣는다.

### Edge Cases

- 형식에 맞지 않는 `X-Trace-Id`(65자 이상, 특수문자)를 보낸 요청은 지금처럼 새 UUID를 받는다.
- 요청 처리 중 예외가 나도 요청이 끝나면 로그 문맥(MDC)이 비워지는 동작은 그대로다.

## 범위 *(필수)*

- **포함**:
  - `TraceIdFilter`가 요청의 `X-Trace-Id`를 읽지 않고 요청마다 새 UUID를 만든다.
  - 응답 헤더 `X-Trace-Id`에 서버가 만든 값을 싣는 동작은 그대로 둔다.
  - 보낸 값이 그대로 돌아온다고 확인하던 테스트를, 보낸 값을 무시한다고 확인하게 바꾼다.
- **제외**:
  - 게이트웨이 도입, 신뢰할 수 있는 앞단 서버가 보낸 값을 받는 장치. 그런 서버가 생기면 그 작업에서 어느 값을 신뢰할지 정한다.
  - 아웃박스(`trace_id` 칼럼)와 Kafka 메시지 헤더로 이어지는 traceId 전파, Kafka consumer가 헤더를 읽는 동작.
  - 다른 필터의 순서.
  - 웹이 응답 헤더를 읽을 수 있게 CORS 노출 헤더를 더하는 일.

## 요구사항 *(필수)*

### 기능 요구사항

- **FR-001**: 서버는 HTTP 요청마다 요청의 `X-Trace-Id` 헤더 값과 상관없이 새 UUID를 만들어 그 요청의 traceId로 쓴다.
- **FR-002**: 서버는 FR-001에서 만든 traceId를 응답 헤더 `X-Trace-Id`에 싣는다.
- **FR-003**: 요청 처리 중 만든 아웃박스와 Kafka 메시지는 FR-001에서 만든 traceId를 이어 쓴다. 이 작업은 그 전파 동작을 바꾸지 않는다.

## 핵심 엔티티 / 데이터 모델 *(데이터를 다루면 필수)*

해당 없음. 저장하는 데이터와 상태 전이를 바꾸지 않는다. 아웃박스의 `trace_id` 칼럼은 형식·뜻이 그대로다.

- ddd 용어집: 해당 없음. 도메인 용어를 새로 쓰거나 바꾸지 않는다(로그 문맥을 다루는 `common.log`만 바뀐다).
- ddd aggregate 경계: 해당 없음. 어느 aggregate도 건드리지 않는다.

## 완료 기준 *(필수)*

- **SC-001**: 형식에 맞는 `X-Trace-Id`를 보내도 응답 헤더와 그 요청 로그의 traceId는 서버가 새로 만든 값이다.
- **SC-002**: 같은 `X-Trace-Id`로 두 번 요청하면 응답의 traceId가 서로 다르다.
- **SC-003**: 아웃박스와 Kafka로 이어지는 traceId 전파 테스트가 고치지 않고 그대로 통과한다.

## 확인 방법 *(필수 — Scenarios 단계가 채운다)*

`scenarios.md`에 있다. 요구사항 FR-001~003과 완료 기준 SC-001~003마다 시나리오가 하나 이상 붙고, 모두 `불변`이다.

## 제약사항 *(필수)*

- `TraceIdFilter`는 로그 문맥(MDC)을 만지는 가장 바깥 필터이고, 요청이 끝나면 `clear()`로 비운다(`docs/conventions/logging.md`의 MDC 정리 규칙). 이 동작을 바꾸지 않는다.
- `LogContext.isValidTraceId`는 Kafka 인터셉터와 아웃박스 생성·relay가 쓰므로 남긴다.

## 가정 (Assumptions)

- 없음.

## Clarifications

### Session 2026-12-21

- 정한 것: `LogContext.isValidTraceId` → 남긴다. 필터만 안 쓰게 된다.
  - 근거: `src/main/java/com/commerce/common/log/kafka/TraceIdRecordInterceptor.java:48` "if (LogContext.isValidTraceId(value)) {", `src/main/java/com/commerce/outbox/stock/application/service/StockRestoreOutboxCreateService.java:58` "return LogContext.isValidTraceId(traceId) ? traceId : null;"
  - 기대는 사실: Kafka 인터셉터와 아웃박스 생성·relay가 이 검사를 계속 쓴다.
  - 돈·데이터: 아니오
- 정한 것: 요청에 실려 온 `X-Trace-Id` 값 → 로그에도 남기지 않는다. 밖에서 정한 값을 로그에 남기면, 같은 값을 여러 요청에 실어 로그를 뒤섞는 문제가 그대로 남는다. 클라이언트가 자기 요청을 찾을 때는 응답 헤더의 값을 쓴다.
  - 근거: `docs/architecture.md:358` "모든 요청에 UUID traceId 발급 → MDC push, 응답 헤더 `X-Trace-Id` 부착"
  - 기대는 사실: 응답 헤더 `X-Trace-Id`에 서버가 만든 값이 실린다(FR-002).
  - 돈·데이터: 아니오

