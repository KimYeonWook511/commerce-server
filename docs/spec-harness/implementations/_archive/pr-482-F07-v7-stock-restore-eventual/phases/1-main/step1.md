# Step 1 — retry-and-unconfirmed-alert

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

재고 복구 소비자가 짧은 장애에는 기다림을 늘려 다시 시도하고, 다시 시도를 다 쓴 메시지와 형식이 깨진 메시지는 DLT로 보낸 뒤 수동 검토 Slack 채널로 "재고 복구 확인 안 됨"을 알린다.

## 관련 문서

> 구현 전에 **읽을** 문서. 확인할 대상은 아래 `## 검증 대상`에 적는다.

- `docs/spec-harness/implementations/F07-v7-stock-restore-eventual/spec.md` — 플랫폼 요구, Edge Cases, Clarifications
- `docs/spec-harness/implementations/F07-v7-stock-restore-eventual/verification.md` — 플랫폼 시나리오
- `docs/spec-harness/implementations/F07-v7-stock-restore-eventual/architecture.md` — 다시 시도 설정 표(값의 정본), 알리는 recoverer, 알림 port와 Slack 구현, 예외 및 실패 처리 표
- `docs/spec-harness/implementations/F07-v7-stock-restore-eventual/adr.md` — ADR-L1, ADR-L2
- `src/main/java/com/commerce/outbox/stock/infrastructure/messaging/StockRestoreKafkaConsumerConfig.java` — 지금의 오류 처리기와 DLT 설정
- `src/main/java/com/commerce/payment/infrastructure/notification/SlackNotificationAdapter.java` — 수동 검토 webhook으로 보내는 법과 빈 주소일 때의 WARN
- `src/test/java/com/commerce/outbox/stock/presentation/consumer/StockRestoreKafkaEventConsumerIntegrationTest.java` — Testcontainers Kafka로 다시 시도와 DLT를 확인하는 지금의 테스트
- `docs/conventions/logging.md` '예외 로깅 표준', `docs/conventions/package-structure.md` '메시지 브로커', `docs/conventions/testing.md`, `docs/conventions/exception.md` '공통 처리를 먼저 고른다'

## 검증 대상

- P-SCN-001 일시 장애 뒤 성공하면 DLT와 알림이 없다 (P-FR-001, F07-SCN-022)
- P-SCN-002 다시 시도를 다 쓰면 DLT 한 번과 주문 식별자·예외 종류·손으로 맞추지 말라는 안내가 실린 알림 (P-FR-002)
- P-SCN-003 형식이 깨진 메시지는 다시 시도 없이 DLT로 가고 알림에 토픽·파티션·오프셋 (P-FR-002)
- P-SCN-004 알림이 실패해도 그 메시지를 다시 처리하지 않고 다음 메시지가 처리된다 (P-FR-002)
- P-SCN-006 운영 프로필 설정과 기본값이 기다림 한도를 지킨다 (P-FR-001)
- P-SCN-007 DLT로 보내기가 실패하면 메시지가 다시 소비되고 알림이 없다 (P-FR-001, P-FR-002)
- P-SCN-008 예외 종류가 바뀌어도 같은 횟수에서 DLT로 간다 (P-FR-001)
- P-SCN-009 DLT를 끄면 DLT로 보내지 않고 알림에 DLT에 남지 않았다고 실린다 (P-FR-002)

## 구현 지시

1. 위 시나리오를 먼저 테스트로 옮긴다. 시나리오가 적은 조건(같은 예외가 이어짐, 두 예외가 번갈아 남, 알림 port가 던짐, DLT로 보내는 recoverer가 던짐, DLT를 끔)과 결과(DLT 레코드 수, 알림 호출과 인자, 다음 메시지 처리)를 그대로 쓴다. 테스트를 어느 클래스에 어떤 이름으로 둘지는 기존 테스트 구조에 맞춘다.
2. `outbox.stock.application.port`에 `StockRestoreAlertPort.notifyStockRestoreUnconfirmed(Long orderId, String eventId, String location, String reason, boolean deadLettered)`를 둔다. `orderId`·`eventId`는 없을 수 있다.
3. `outbox.stock.infrastructure.messaging`에 `ConsumerAwareRecordRecoverer`를 구현한 알리는 recoverer를 둔다. 순서(원인 예외 ERROR → DLT로 보내기 → 알림)와 알림 내용·형식은 `architecture.md` '알리는 recoverer'를 따른다. DLT로 보내기가 던지면 원인 예외를 `addSuppressed`로 담아 던지고 알리지 않는다. 알림이 던지면 잡아서 ERROR(예외를 마지막 인자로)를 남기고 정상으로 끝낸다.
4. `StockRestoreKafkaConsumerConfig`가 이 recoverer를 오류 처리기에 붙인다. DLT를 끈 설정에서도 붙인다. 다시 시도 값과 `@Value` 기본값, `setResetStateOnExceptionChange(false)`는 `architecture.md` '다시 시도 설정' 표대로 하고, DLT 목적지를 고를 때 남기던 WARN은 없앤다.
5. `application-prod.yml`·`application-local.yml`의 재고 복구 소비자 다시 시도 값을 같은 표대로 바꾼다. `application-test.yml`은 그대로 둔다.
6. `SlackNotificationAdapter`가 `StockRestoreAlertPort`도 구현해 `AlertKind.MANUAL_REVIEW`로 보낸다. 문구에 주문 식별자(없으면 위치), 이벤트 식별자, 위치(`토픽-파티션@오프셋`), 예외 종류(단순 클래스 이름), DLT에 남았는지, "재고가 돌아왔는지 확인되지 않았으니 손으로 맞추지 말 것"을 싣는다. Slack 문구 이스케이프와 빈 주소일 때의 WARN은 기존 것을 쓴다.
7. spec에 적지 않은 예외를 만나 공통 처리로 두었으면 `docs/spec-harness/implementations/F07-v7-stock-restore-eventual/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 알림에 예외 메시지를 싣는 것. 이유: SQL과 값이 들어갈 수 있다(`architecture.md` '알리는 recoverer').
- 하지 마라: 알림 실패를 소비자에게 다시 던지는 것. 이유: Slack이 멈춘 동안 같은 메시지를 되풀이해 파티션의 다른 복구가 모두 멈춘다(`spec.md` Clarifications).
- 하지 마라: 새 알림 종류나 Slack 설정 키를 더하는 것. 이유: 운영 프로필은 주소가 빈 알림 종류가 있으면 기동하지 않아 배포 전에 환경 변수를 넣어야 한다(`spec.md` Clarifications).
- 하지 마라: `StockRestoreOutboxConsumeService`의 트랜잭션, 처리 기록, 재고 증가를 바꾸는 것. 이유: 재고가 한 번만 돌아오는 보장이 거기에 있고 이번 범위가 아니다.
- 하지 마라: `application-test.yml`의 다시 시도 값을 늘리는 것. 이유: 통합 테스트가 느려진다. 운영 값은 단위 테스트로 확인한다.
- 하지 마라: outbox 생성·발행, 주문 만료, 결제·환불 흐름을 건드리는 것. 이유: 이번 범위 밖이다(Kafka가 멈출 때의 만료 지연은 이슈 #385).
- 하지 마라: `docs/spec-harness/implementations/F07-v7-stock-restore-eventual/upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드·테스트 이름·주석에 `F07-FR-…`·`F07-SC-…`·`F07-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: `CLAUDE.md` '핵심 규칙'. 근거가 필요하면 문장으로 적는다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
# expect: 1
grep -rqE "(F[0-9]{2}-(FR|SC|SCN)|P-(FR|SCN)|ADR-L)-?[0-9]" src
```
