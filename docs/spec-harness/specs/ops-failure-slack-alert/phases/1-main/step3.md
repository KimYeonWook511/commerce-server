# Step 3 — scheduled-job-failure-alert

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

정기 작업의 실패가 성공 없이 3분 이어지면 `scheduled-job-failure` 주소로 알리고, 이어지는 동안 1시간마다 다시 알린다.

## 관련 문서

- `docs/spec-harness/specs/ops-failure-slack-alert/spec.md` — 용어, 요구사항, Edge Cases
- `docs/spec-harness/specs/ops-failure-slack-alert/scenarios.md` — 이 step이 테스트로 옮길 시나리오
- `docs/spec-harness/specs/ops-failure-slack-alert/architecture.md` — 클래스 책임, 데이터 흐름, 문구
- `docs/conventions/testing.md` — 테스트 작성 규칙과 태그
- `src/main/java/com/commerce/common/alert/` — step 1·2에서 만든 보내기와 실행기
- `src/main/java/com/commerce/payment/presentation/scheduler/`, `src/main/java/com/commerce/outbox/stock/presentation/scheduler/StockRestoreOutboxScheduler.java`
- `src/main/java/com/commerce/order/presentation/scheduler/OrderExpirationJobScheduler.java`, `src/main/java/com/commerce/order/presentation/batch/listener/OrderExpirationJobListener.java`
- `src/main/java/com/commerce/payment/application/support/PgAuthFailureAlert.java` — 이어지는 실패를 메모리에 두는 지금 방식
- `src/test/java/com/commerce/architecture/ArchitectureRulesTest.java`

## 검증 대상

- SCN-006 회차가 실패한 뒤 성공하면 알리지 않는다 (FR-004)
- SCN-007 정기 작업의 실패가 3분 이어지면 알린다 (FR-004)
- SCN-008 함께 실패하는 정기 작업을 한 알림에 모은다 (FR-004)
- SCN-009 이어지는 실패를 1시간마다 다시 알린다 (FR-005)
- SCN-010 주문 만료 배치가 실패 상태로 끝난 것도 실패로 센다 (FR-004, FR-011)
- SCN-015 정기 작업 실패 알림이 자기 주소로 간다 (FR-007)
- SCN-022 예외 메시지가 이어지는 실패 알림에 없다 (FR-011, SC-004)
- SCN-024 Slack이 답하지 않아도 정기 작업이 기다리지 않는다 (FR-009, FR-012, SC-002)
- SCN-026 이어지는 실패의 알림이 실패하면 1분 뒤부터 다시 보낸다 (FR-005, FR-012)
- SCN-028 정기 작업의 예외 로그가 그대로 남는다 (FR-012)
- SCN-030 여러 실패가 동시에 기록돼도 알림은 하나다 (FR-004, FR-006, FR-013)
- SCN-032 알림을 세다 예외가 나도 정기 작업은 그대로 끝난다 (FR-012)

## 구현 지시

1. 위 "검증 대상"의 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오가 적은 값과 경계를 그대로 쓴다.
2. `architecture.md`의 "데이터 흐름 — 이어지는 실패"대로 `SustainedFailureAlert`를 만든다. 알림 종류와 이름을 받아, 정기 작업 말고 다른 종류도 같은 부품으로 다룬다.
3. `common.scheduling.ScheduledJobRunner`를 만들고 `@Scheduled` 메서드 열 개가 `spec.md` "용어"의 작업 이름으로 이것을 거치게 한다. 예외는 기록한 뒤 다시 던진다. 예외 없이 실패로 끝나는 할 일은 실패를 결과로 돌려주고, 성공·실패는 `ScheduledJobRunner`만 기록한다.
4. 주문 만료는 배치 실행 결과가 실패 상태이거나 실행하지 못했으면 실패를 결과로 돌려준다. 마지막 예외 종류는 Spring Batch step의 것까지 포함한 실패 예외에서 읽고, 없으면 종료 코드(예: `FAILED`)만 쓴다. 종료 설명은 예외 메시지가 들어 있어 쓰지 않는다. 지금 로그는 그대로 두고 새 예외를 던지지 않는다.
5. `@Scheduled` 메서드가 `ScheduledJobRunner`를 부르지 않으면 실패하는 규칙을 `ArchitectureRulesTest`에 더하고, `docs/conventions/package-structure.md`의 스케줄러 예시와 "규칙을 강제하는 곳" 표를 이에 맞춘다.
6. 동시 기록은 여러 스레드가 실제 `SustainedFailureAlert`에 기록해 나간 알림 수를 본다.
7. spec에 적히지 않은 예외 상황을 만나면 멈추고 `status: blocked`로 끝낸다. 사용자가 공통 처리로 두기로 한 것은 `docs/spec-harness/specs/ops-failure-slack-alert/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 정기 작업 스레드에서 Slack을 부르는 것. 이유: Slack이 멈추면 환불 발송 같은 다음 회차가 늦어진다.
- 하지 마라: 대상 하나의 실패를 잡고 계속 도는 회차를 실패로 세는 것. 이유: 회차가 통째로 실패한 것만 알리기로 했다.
- 하지 마라: 정기 작업의 간격·스레드 풀·처리 순서를 바꾸는 것. 이유: 결제와 환불의 시간 약속이 여기에 기댄다.
- 하지 마라: 실패를 기록하려고 예외를 삼키는 것. 이유: 스케줄러가 남기는 ERROR 로그가 사라진다.
- 하지 마라: 테스트 이름·주석·코드에 시나리오 ID(`SCN-###`)나 요구 ID(`FR-###`)를 남기는 것. 이유: 저장소 규칙(`CLAUDE.md` 핵심 규칙 4)이다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew batchTest
./gradlew concurrencyTest
```
