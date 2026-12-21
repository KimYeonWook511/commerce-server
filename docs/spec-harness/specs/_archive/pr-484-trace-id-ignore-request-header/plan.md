# Plan: trace-id-ignore-request-header

> 이 문서는 **이 spec의 총괄 설계서**다. "무엇을·왜"(spec.md)를 받아 "어떻게 만들 것인가"를 정한다.
> 요구와 `불변` 시나리오는 이 plan이 확정되어 Design이 닫힐 때 동결된다.

- 상태: Draft

---

## Summary

- 요구: 요청의 `X-Trace-Id`와 상관없이 서버가 요청마다 새 UUID를 traceId로 쓰고 응답 헤더에 싣는다.
- 접근: `TraceIdFilter`가 요청 헤더를 읽지 않고 `UUID.randomUUID()`만 쓰게 한다. 필터 순서, MDC 정리, 아웃박스·Kafka 전파는 그대로 둔다.

## 기술 맥락

- **스택**: 이 저장소의 규칙 문서를 따른다. 바뀌는 것 없음.
- **새 의존성**: 없음
- **성능·제약**: 해당 없음
- **규모·범위**: 해당 없음
- **미해결 기술 선택**: 없음

## 원칙 점검

- **위험영역 점검**: 결제·인증·데이터 모델·상태 전이에 닿지 않는다. 아웃박스 `trace_id`에 들어가는 값은 여전히 `LogContext.isValidTraceId` 형식을 지키는 UUID다. spec.md에 미확정 마커가 없다.
- **참조 규약 위반 여부**: 위반 없음.
  - `docs/conventions/logging.md`의 MDC 정리 규칙: 가장 바깥 필터가 `finally`에서 `clear()`한다. 이 동작을 바꾸지 않는다.
  - `docs/conventions/package-structure.md`: `common.log.filter` 안에서만 바뀐다.
  - `docs/conventions/testing.md`: 필터 단위 테스트와 `@WebMvcTest` 슬라이스 테스트는 `./gradlew test`가 돌린다. Kafka 전파 통합 테스트는 `@Tag("docker")`라 `./gradlew integrationTest`가 돌린다.
- **트랜잭션 경계 점검**: 해당 없음. 외부 호출과 트랜잭션이 없다.
- **시나리오 충족 점검**: SCN-001~004는 필터 단위 테스트와 MockMvc 슬라이스 테스트로 확인한다. SCN-005는 기존 아웃박스 생성·relay 단위 테스트와 Kafka traceId 전파 통합 테스트를 고치지 않고 돌려 확인한다.
- **ddd 검사**: 도메인 모델을 건드리지 않아 해당 없음.

## 구조 결정

- `TraceIdFilter.doFilterInternal`에서 요청 헤더를 읽는 줄을 지우고 traceId를 `UUID.randomUUID().toString()`으로만 만든다. 필터는 더는 `LogContext.isValidTraceId`를 부르지 않는다.
- `LogContext.isValidTraceId`와 `TRACE_ID_HEADER`는 그대로 둔다. Kafka 인터셉터와 아웃박스가 쓴다.
- 테스트
  - `TraceIdFilterTest`: 보낸 값을 다시 쓴다고 확인하던 테스트를, 형식에 맞는 값을 보내도 UUID가 나오고 MDC 값과 응답 헤더가 같다고 확인하게 바꾼다. 형식에 맞지 않는 값을 보내는 두 테스트는 SCN-004로 남긴다.
  - `TraceIdFilterIntegrationTest`: 보낸 값이 그대로 돌아온다고 확인하던 테스트를, 보낸 값과 다른 UUID가 돌아온다고 확인하게 바꾼다. 같은 헤더로 두 번 보내면 traceId가 서로 다르다는 테스트를 더한다.
- 루트 문서(Root Sync에서 반영)
  - `docs/conventions/logging.md`의 "MDC" 절: Filter가 traceId를 넣는다는 문장에 요청 헤더 `X-Trace-Id`는 받지 않고 요청마다 새로 만든다는 것을 더한다.
  - `docs/architecture.md`의 필터 표는 이미 "모든 요청에 UUID traceId 발급"이라 고치지 않는다.

## 설계 문서 구성 (이 spec에서 작성할 하위 문서)

- [ ] `architecture.md` — 구조 변경 없음
- [ ] `data-model.md` — 도메인 모델 변경 없음
- [ ] `db-schema.md` — 스키마 변경 없음
- [ ] `api-spec.md` — API 계약 변경 없음(`docs/api-spec.md`에 `X-Trace-Id`가 없다)
- [x] `adr.md` — 요청 헤더를 믿지 않는다는 결정
- [ ] `research.md` — 해당 없음

## Phase 구성 *(필수)*

통합 지점이 한 번이라 나누지 않는다.

- **`1-main`**: 필터 변경과 테스트 수정. 이 phase 끝에 "형식에 맞는 `X-Trace-Id`를 보내도 서버가 만든 UUID가 쓰이고, 아웃박스·Kafka traceId 전파 테스트가 그대로 통과한다"가 검증된다.

## 복잡도·예외 기록

해당 없음.
