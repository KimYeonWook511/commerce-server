# Architecture: F07-v7-stock-restore-eventual

> 이 문서는 `plan.md`가 정한 구조 결정을 **구조·레이어·데이터 흐름 수준으로 구체화**한 하위 문서다.
> 총괄 설계·기술 맥락·어떤 설계 문서를 만들지는 `plan.md`를 본다.
>
> 시스템의 현재 진실은 루트 `docs/architecture.md`이며, Root Sync 단계에서 그쪽을 현재 상태로 갱신한다(이번에 안 바뀐 부분은 보존).

---

## 개요

- 재고 복구 Kafka 소비자의 실패 처리만 바뀐다. outbox 생성·발행, 소비 서비스의 처리 기록과 재고 증가는 그대로다.

## 변경 대상

| 위치 | 바뀌는 것 |
| --- | --- |
| `outbox.stock.application.port` | 재고 복구 확인 안 됨 알림 port를 새로 둔다 |
| `outbox.stock.infrastructure.messaging` | 알리는 recoverer를 새로 두고, `StockRestoreKafkaConsumerConfig`가 그것을 오류 처리기에 붙인다. 다시 시도 기본값을 바꾸고 DLT 목적지를 고를 때 남기던 WARN을 없앤다 |
| `payment.infrastructure.notification` | `SlackNotificationAdapter`가 재고 복구 알림 port도 구현해 수동 검토 webhook으로 보낸다 |
| `application-prod.yml`·`application-local.yml` | 재고 복구 소비자의 다시 시도 값을 바꾼다. `application-test.yml`은 테스트가 느려지지 않게 그대로 둔다 |

## 설계 방향

### 다시 시도 설정

| 설정 | 지금 | 바꾼 뒤 |
| --- | --- | --- |
| `outbox.stock-restore.consumer.retry.max-attempts` (처음 시도 포함) | 3 | 9 |
| `initial-interval-millis` | 1000 | 1000 |
| `multiplier` | 2.0 | 2.0 |
| `max-interval-millis` | 10000 | 30000 |
| 예외 종류가 바뀔 때 횟수 (`DefaultErrorHandler.setResetStateOnExceptionChange`) | 처음부터 센다(기본값 true) | 이어 센다(false). 설정 키를 두지 않는다 |

- 이 표가 다시 시도 값의 정본이다. 기다리는 시간은 1·2·4·8·16·30·30·30초로, 합이 121초라 `spec.md` P-FR-001의 한도 안이다.
- `spec.md` P-FR-001의 한도는 DLT로 보내거나 성공하기까지 한 바퀴에 대한 것이다. DLT로 보내기가 실패해 메시지를 다시 소비하면 새 바퀴로 센다.
- 횟수를 처음부터 세면 DB 재시작 중 연결 예외와 커넥션 획득 예외가 번갈아 날 때마다 기다림이 1초부터 다시 시작해 한도가 지켜지지 않는다.
- 코드의 `@Value` 기본값도 같은 값으로 바꾼다. 설정이 빠진 프로필도 같은 정책을 쓴다.

### 알리는 recoverer

- `ConsumerAwareRecordRecoverer`를 구현하고, 생성할 때 DLT로 보내는 recoverer(`DeadLetterPublishingRecoverer`, DLT를 끄면 없음)와 알림 port를 받는다.
- 순서는 원인 예외를 ERROR와 전체 stack으로 남기기 → DLT로 보내기 → 알림이다. 사람이 손대야 풀리는 실패라 ERROR다(`docs/conventions/logging.md` '예외 로깅 표준'). DLT를 끄면 DLT로 보내기를 건너뛴다.
- DLT로 보내기가 던지면 원인 예외를 그 예외에 `addSuppressed`로 담아 던진다(`docs/conventions/exception.md` '보상 catch 안의 2차 작업').
- 알림 내용:
  - 주문 식별자: 레코드 값을 `OutboxRelayMessage`로 읽어 `aggregateType`이 `ORDER`면 `aggregateId`. 읽지 못하면 없음
  - 이벤트 식별자: 같은 메시지의 `eventId`. 읽지 못하면 없음
  - 위치: 원래 토픽·파티션·오프셋을 `토픽-파티션@오프셋` 형식으로. 늘 싣는다
  - 이유: 리스너가 던진 예외의 단순 클래스 이름(`getSimpleName()`). spring-kafka가 `ListenerExecutionFailedException`으로 감쌌으면 그 원인의 클래스 이름이다. 예외 메시지는 싣지 않는다(SQL·값이 들어갈 수 있다)
  - DLT에 남았는지
  - 안내: 재고가 돌아왔는지 확인되지 않았으니 손으로 맞추지 말 것(`spec.md` Edge Cases)

### 알림 port와 Slack 구현

- port: `StockRestoreAlertPort.notifyStockRestoreUnconfirmed(Long orderId, String eventId, String location, String reason, boolean deadLettered)`. `orderId`·`eventId`는 없을 수 있다.
- port는 application에 두고 infrastructure의 recoverer가 부른다. 브로커 예외의 DLQ 처리는 adapter가 맡으므로(`docs/conventions/package-structure.md` '메시지 브로커') 알릴지 정하는 일도 recoverer에 둔다.
- `SlackNotificationAdapter`가 이 port를 함께 구현하고 `AlertKind.MANUAL_REVIEW`로 보낸다. 주소가 비면 지금처럼 WARN 로그로 대신하고, 보내다 실패하면 `SlackWebhookException`을 던진다.

## 데이터 흐름

1. 리스너가 메시지를 읽고 소비 서비스를 부른다. 실패하면 트랜잭션이 롤백돼 처리 기록과 재고가 함께 남지 않는다.
2. 오류 처리기가 다음 기다림만큼 소비자 스레드에서 잠든 뒤 그 오프셋으로 되돌려 다시 poll한다. 형식이 깨진 메시지(`KafkaConsumeNonRetryableException`)는 기다리지 않고 바로 다음 단계(알리는 recoverer)로 간다.
3. 다시 시도를 다 쓰면 알리는 recoverer가 ERROR를 남기고, DLT로 보내고, 알린다. recoverer가 정상으로 끝나면 그 오프셋을 커밋하고 다음 메시지로 간다.

## 예외 및 실패 처리

| 실패 | 처리 | 근거 |
| --- | --- | --- |
| 소비 서비스가 일시 장애로 실패 | 위 설정대로 다시 시도 | P-FR-001 |
| 같은 메시지가 다시 시도 중 다른 서버로 넘어가거나 두 번 소비됨 | 처리 기록의 유일 인덱스와 사전 확인이 두 번째를 건너뛴다 | P-FR-003 |
| 다시 시도 중 예외 종류가 바뀜 | 횟수를 이어 센다(위 '다시 시도 설정') | P-SCN-008 |
| DLT로 보내기 실패 | 원인 예외를 `addSuppressed`로 담아 던진다. spring-kafka 3.3.11은 recoverer가 던지면 그 메시지를 되돌려 다시 소비하고, `resetStateOnRecoveryFailure` 기본값으로 다시 시도 횟수를 처음부터 센다(`FailedRecordTracker.attemptRecovery`, `SeekUtils.doSeeks`). 이때 spring-kafka가 ERROR와 stack을 남긴다. 알림은 보내지 않는다 | P-SCN-007 |
| 알림 보내기 실패 | 잡아서 주문 식별자·위치와 함께 ERROR 로그를 남기고(예외를 마지막 인자로) 정상으로 끝낸다. 던지면 위 줄처럼 같은 메시지를 다시 소비하고 DLT에 또 보낸다 | `spec.md` Clarifications, P-SCN-004 |
| 재고 행 없음 같은 영구 실패 | 일시 장애와 같이 다시 시도한 뒤 DLT로 보내고 알린다 | `spec.md` Clarifications |
| 커밋은 됐는데 서버가 결과를 받지 못하고, 장애가 다시 시도 시간을 넘김 | 재고가 이미 돌아온 메시지가 DLT로 가고 알려진다. 알림이 "확인 안 됨"인 까닭이다 | `spec.md` Edge Cases |
| 알림 뒤 오프셋 커밋 전에 서버가 멈춤 | 다른 서버가 다시 소비해 처리 기록으로 건너뛰거나 재고를 돌린다. 다시 실패하면 DLT 기록과 알림이 한 번 더 생긴다. 이미 나간 알림은 그대로다 | `spec.md` Edge Cases |
| DLT를 끈 설정 | DLT로 보내지 않고 ERROR와 알림만 남긴다. 알림에 DLT에 남지 않았다고 싣는다 | P-SCN-009 |

## 테스트 포인트

- 일시 실패 뒤 성공하면 DLT와 알림이 없다(P-SCN-001). 다 실패하면 DLT 한 번과 알림 한 번(P-SCN-002). 깨진 메시지는 위치만 실린 알림(P-SCN-003). 알림이 던져도 다음 메시지가 처리된다(P-SCN-004).
- 같은 이벤트를 두 번, 동시에 소비해도 재고가 한 번만 는다(P-SCN-005).
- 다시 시도 기본값과 운영 설정이 기다림의 합과 한 번의 기다림 한도를 지킨다(P-SCN-006).
- DLT로 보내는 recoverer가 던지면 알리는 recoverer도 던지고 알림이 없다(P-SCN-007).
- 두 종류의 예외를 번갈아 던져도 같은 횟수에서 DLT로 간다(P-SCN-008). DLT를 끄면 알림에 DLT에 남지 않았다고 실린다(P-SCN-009).
