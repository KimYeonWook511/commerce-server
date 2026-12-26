# Step 2 — server-error-alert

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

요청이 서버 오류로 끝나면 첫 건은 바로, 그 뒤는 10분마다 묶어 `server-error` 주소로 알린다.

## 관련 문서

- `docs/spec-harness/specs/ops-failure-slack-alert/spec.md` — 용어, 요구사항, Edge Cases
- `docs/spec-harness/specs/ops-failure-slack-alert/scenarios.md` — 이 step이 테스트로 옮길 시나리오
- `docs/spec-harness/specs/ops-failure-slack-alert/architecture.md` — 클래스 책임, 데이터 흐름, 문구
- `docs/conventions/testing.md` — 테스트 작성 규칙과 태그
- `src/main/java/com/commerce/common/exception/GlobalExceptionHandler.java`
- `src/main/java/com/commerce/common/log/filter/` — 필터 등록 방식과 순서, traceId
- `src/main/java/com/commerce/common/alert/` — step 1에서 만든 종류와 Slack 보내기
- `src/test/java/com/commerce/common/exception/GlobalExceptionHandlerWebMvcTest.java`, `GlobalExceptionHandlerTest.java`

## 검증 대상

- SCN-001 첫 서버 오류를 바로 알린다 (FR-001, FR-002)
- SCN-002 10분 안의 오류를 한 번에 알린다 (FR-002, SC-001)
- SCN-003 10분 동안 오류가 없으면 묶음을 보내지 않고, 그 뒤 첫 오류는 바로 알린다 (FR-002)
- SCN-004 필터에서 난 예외도 알린다 (FR-001)
- SCN-005 다섯 종류가 넘으면 많은 다섯 개와 나머지 수를 싣는다 (FR-002)
- SCN-015 서버 오류 알림이 자기 주소로 간다 (FR-007)
- SCN-017 틀린 요청의 500은 알리지 않는다 (FR-003)
- SCN-018 회원이 연결을 끊은 것은 알리지 않는다 (FR-003)
- SCN-019 503은 서버 오류로 알리지 않는다 (FR-001)
- SCN-021 서버 오류 주소가 비면 WARN 로그로 대신한다 (FR-008)
- SCN-022 예외 메시지와 실제 요청 값이 알림에 없다 (FR-011, SC-004)
- SCN-023 여러 요청이 동시에 500으로 끝나도 건수가 맞다 (FR-002, SC-001)
- SCN-024 Slack이 답하지 않아도 요청이 기다리지 않는다 (FR-009, FR-012, SC-002)
- SCN-025 서버 오류 알림이 실패하면 건수를 다음 묶음에 더한다 (FR-002, FR-012)
- SCN-027 DB가 멈춰도 알림이 나간다 (FR-010)
- SCN-029 묶음을 보낸 뒤의 오류는 다음 10분에 모은다 (FR-002, SC-001)
- SCN-032 알림을 세다 예외가 나도 요청은 그대로 끝난다 (FR-012)

## 구현 지시

1. 위 "검증 대상"의 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오가 적은 값과 경계를 그대로 쓴다.
2. `architecture.md`의 "데이터 흐름 — 서버 오류"대로 `OpsAlertExecutor`, `ServerErrorAlert`, `ServerErrorAlertFilter`를 만든다.
3. `OpsAlertExecutor`는 테스트에서 바꿔 끼워 시간을 직접 움직일 수 있어야 한다. 시각은 `Clock` 빈에서 읽는다.
4. `GlobalExceptionHandler`는 지금 ERROR를 남기는 자리에서만 예외를 요청 속성에 담는다. 응답 본문·상태 코드·로그는 바꾸지 않는다.
5. 필터는 다른 필터처럼 `FilterRegistrationBean`으로 등록하고 `TraceIdFilter`와 `AccessLogFilter` 사이에 둔다. 전파된 예외는 넘긴 뒤 그대로 다시 던진다.
6. DB가 멈춘 경우는 전체 컨텍스트에서 DB 연결을 얻지 못하게 만들고 실제 요청을 보내 확인한다. 동시 기록은 여러 스레드가 실제 `ServerErrorAlert`에 기록하는 동안 보내는 스레드도 함께 돌려, 끝난 뒤 건수의 합이 맞고 남은 건수가 없는지 본다.
7. spec에 적히지 않은 예외 상황을 만나면 멈추고 `status: blocked`로 끝낸다. 사용자가 공통 처리로 두기로 한 것은 `docs/spec-harness/specs/ops-failure-slack-alert/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 요청 스레드에서 Slack을 부르는 것. 이유: 응답이 최대 5초 늦어지고 500이 쏟아질 때 스레드가 묶인다.
- 하지 마라: 알림에 예외 메시지, 실제 주소의 값, query string, 회원 식별자를 싣는 것. 이유: 이메일 같은 개인정보가 들어 있을 수 있다.
- 하지 마라: 연결 끊김을 메시지 문구나 `DisconnectedClientHelper`로 가르는 것. 이유: DB 연결이 끊긴 예외도 같은 문구나 `EOFException`을 가져 진짜 장애가 빠진다.
- 하지 마라: `OpsAlertExecutor`가 쓰는 실행기를 스프링 빈으로 등록하는 것. 이유: 풀을 지정하지 않은 정기 작업이 어느 풀에서 돌지에 영향을 준다.
- 하지 마라: 틀린 요청의 500 응답이나 ERROR 로그를 바꾸는 것. 이유: 응답 계약과 로그 정리는 이 작업의 범위 밖이다.
- 하지 마라: `ServerErrorAlertFilter`에 `@Component`를 붙이는 것. 이유: 모든 `@WebMvcTest`가 이 필터의 의존 빈을 요구하게 된다.
- 하지 마라: 테스트 이름·주석·코드에 시나리오 ID(`SCN-###`)나 요구 ID(`FR-###`)를 남기는 것. 이유: 저장소 규칙(`CLAUDE.md` 핵심 규칙 4)이다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew concurrencyTest
```
