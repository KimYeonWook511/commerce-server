# Step 4 — publish-and-login-store-failure-alert

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

재고 복구 메시지를 Kafka로 보내지 못하는 상태와 로그인 저장소에 닿지 못하는 상태가 3분 이어지면 각자의 주소로 알린다.

## 관련 문서

- `docs/spec-harness/specs/ops-failure-slack-alert/spec.md` — 용어, 요구사항, Edge Cases
- `docs/spec-harness/specs/ops-failure-slack-alert/scenarios.md` — 이 step이 테스트로 옮길 시나리오
- `docs/spec-harness/specs/ops-failure-slack-alert/architecture.md` — 클래스 책임, 데이터 흐름, 문구
- `docs/conventions/testing.md` — 테스트 작성 규칙과 태그
- `src/main/java/com/commerce/common/alert/SustainedFailureAlert.java` — step 3에서 만든 것
- `src/main/java/com/commerce/outbox/stock/infrastructure/messaging/StockRestoreKafkaEventProducer.java` — 기록할 자리
- `src/main/java/com/commerce/outbox/stock/application/usecase/StockRestoreOutboxRelayUseCase.java` — `StockRestoreKafkaEventProducer`를 부르는 흐름. 고치지 않는다
- `docs/conventions/logging.md`
- `src/main/java/com/commerce/auth/infrastructure/cache/RedisLoginStore.java`
- `src/test/java/com/commerce/outbox/stock/application/usecase/StockRestoreOutboxRelayUseCaseTest.java`, `src/test/java/com/commerce/auth/infrastructure/cache/RedisLoginStoreTest.java`

## 검증 대상

- SCN-011 재고 복구 메시지를 3분 넘게 못 보내면 알린다 (FR-006)
- SCN-012 메시지 하나라도 보내면 이어지는 실패가 끝난다 (FR-006)
- SCN-013 로그인 저장소에 3분 넘게 닿지 못하면 알린다 (FR-013)
- SCN-014 로그인 저장소가 답하면 이어지는 실패가 끝난다 (FR-013)
- SCN-015 두 알림이 자기 주소로 간다 (FR-007)
- SCN-031 보낼 메시지가 없던 회차와 DB 표시 실패는 세지 않는다 (FR-006)
- SCN-032 알림을 세다 예외가 나도 메시지 보내기와 로그인은 그대로 끝난다 (FR-012)

## 구현 지시

1. 위 "검증 대상"의 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오가 적은 값과 경계를 그대로 쓴다.
2. `StockRestoreKafkaEventProducer`는 Kafka로 보내는 호출이 끝나면 성공이나 실패를 기록한다. 메시지를 만들다 난 실패는 기록하지 않고, 던지는 예외는 그대로 둔다.
3. `RedisLoginStore`의 세 동작(만들기, 교체, 끝내기)은 저장소가 답하면 성공, `DataAccessException`이면 실패로 기록한다. 던지는 예외와 WARN 로그는 그대로 둔다. 저장소가 답했지만 교체를 거절한 것은 성공이다.
4. 재고 복구 메시지 보내기와 로그인 저장소는 동작별로 나누지 않고 종류마다 이름 하나로 기록한다.
5. 실제 `SustainedFailureAlert`와 고정한 시각으로 시나리오의 시각 경계를 본다.
6. `docs/conventions/logging.md`에 로그 수준이 알림을 정하지 않는다는 것과 어떤 실패가 알림으로 가는지를 적는다.
7. spec에 적히지 않은 예외 상황을 만나면 멈추고 `status: blocked`로 끝낸다. 사용자가 공통 처리로 두기로 한 것은 `docs/spec-harness/specs/ops-failure-slack-alert/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 로그인·재발급·로그아웃·가입의 응답이나 저장소 호출 순서를 바꾸는 것. 이유: 인증은 위험영역이고 이 작업은 알림만 더한다.
- 하지 마라: 세션 식별자(`sid`)나 이벤트 식별자를 알림에 싣는 것. 이유: 이어지는 장애 하나를 알리는 데는 필요 없고 로그에 이미 있다.
- 하지 마라: 결제사 서킷이 막은 503을 알리는 것. 이유: 운영자가 고칠 수 없어 알리지 않기로 했다.
- 하지 마라: 테스트 이름·주석·코드에 시나리오 ID(`SCN-###`)나 요구 ID(`FR-###`)를 남기는 것. 이유: 저장소 규칙(`CLAUDE.md` 핵심 규칙 4)이다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
```
