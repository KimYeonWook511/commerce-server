# Architecture: ops-failure-slack-alert

## 개요

- 결제 모듈 안에 있던 Slack 보내기를 공통 자리로 옮기고, 새 알림 넷을 더한다. 결제 모듈의 infrastructure가 `outbox`의 port를 구현하던 의존이 없어진다.

## 변경 대상

### `common.alert` (새로 만든다)

| 클래스 | 책임 |
| --- | --- |
| `OpsAlertKind` | 알림 종류 아홉과 설정 키. 아래 표 |
| `slack.SlackAlertProperties` | 종류마다의 주소, 제한 시간, 모든 주소 검사를 켤지(`requireAllWebhooks`). 검사는 지금처럼 이 설정 묶음의 생성자에서 한다. `toString()`에도 주소가 나오지 않는다 |
| `slack.SlackWebhookClient`, `slack.SlackWebhookException` | 지금 것을 옮긴다. 동작은 그대로다 |
| `slack.SlackAlertSender` | 종류와 문구를 받아 이스케이프하고 부른 스레드에서 보낸다. 주소가 비면 WARN을 남기고 false를 돌려준다 |
| `OpsAlertExecutor` | 새 알림을 보내는 스레드 하나(데몬). 바로 실행과 나중에 실행을 받는다. 서버가 내려갈 때 기다리지 않는다 |
| `ServerErrorAlert` | 서버 오류를 세고 묶어 보낸다 |
| `ServerErrorAlertFilter` | 요청이 끝난 뒤 표시된 예외를 `ServerErrorAlert`에 넘긴다. 전파된 예외는 잡아 넘기고 다시 던진다 |
| `ServerErrorAlertFilterConfig` | 위 필터를 `TraceIdFilter`와 `AccessLogFilter` 사이에 등록한다 |
| `ExceptionKind` | 예외에서 알림에 실을 예외 종류를 읽는다 |
| `SustainedFailureAlert` | 이어지는 실패를 세고 알린다 |

`OpsAlertExecutor`는 스프링 빈 `TaskScheduler`나 `ScheduledExecutorService`로 등록하지 않는다. 등록하면 풀을 지정하지 않은 정기 작업이 어느 풀에서 돌지에 영향을 준다.

### 알림 종류

| 설정 키 | 환경변수(`PROD_`·`LOCAL_` 접두) | 알림 |
| --- | --- | --- |
| `manual-review` | `SLACK_WEBHOOK_MANUAL_REVIEW` | 사람이 확인할 결제·환불 |
| `refund-double-canceled` | `SLACK_WEBHOOK_REFUND_DOUBLE_CANCELED` | 두 번 취소된 환불 |
| `pg-auth-failure` | `SLACK_WEBHOOK_PG_AUTH_FAILURE` | 결제사 키 인증 실패 |
| `reconcile-backlog` | `SLACK_WEBHOOK_RECONCILE_BACKLOG` | 대사·환불 발송 밀림 |
| `stock-restore-unconfirmed` | `SLACK_WEBHOOK_STOCK_RESTORE_UNCONFIRMED` | 재고 복구 확인 안 됨 |
| `stock-restore-publish-failure` | `SLACK_WEBHOOK_STOCK_RESTORE_PUBLISH_FAILURE` | 재고 복구 메시지 보내기 실패 |
| `server-error` | `SLACK_WEBHOOK_SERVER_ERROR` | 서버 오류 |
| `scheduled-job-failure` | `SLACK_WEBHOOK_SCHEDULED_JOB_FAILURE` | 정기 작업 실패 |
| `login-store-failure` | `SLACK_WEBHOOK_LOGIN_STORE_FAILURE` | 로그인 저장소 실패 |

설정 접두사는 `payment.notification.slack`에서 `ops-alert.slack`으로 바꾼다. 옛 이름은 남기지 않는다.

### 고치는 곳

| 자리 | 바뀌는 것 |
| --- | --- |
| `payment.infrastructure.notification.SlackNotificationAdapter` | `NotificationPort`만 구현하고 `SlackAlertSender`로 보낸다. 문구는 그대로, 종류만 나눈다 |
| `outbox.stock.infrastructure.notification` (새로) | `StockRestoreAlertPort`를 구현하는 adapter. 문구는 그대로 |
| `GlobalExceptionHandler` | ERROR로 남기는 자리에서 예외를 요청 속성에 표시한다. 응답과 로그는 그대로 |
| `common.scheduling.ScheduledJobRunner` (새로) | 이름과 할 일을 받아 돌리고 성공·실패를 `SustainedFailureAlert`에 넘긴다. 예외는 다시 던진다. 예외 없이 실패로 끝나는 할 일은 실패를 결과(`ScheduledJobResult`)로 돌려준다. 회차의 성공·실패는 이 클래스만 기록한다 |
| 스케줄러 네 개 | `@Scheduled` 메서드 열 개가 `ScheduledJobRunner`를 거친다 |
| `OrderExpirationJobScheduler` | 배치가 실패 상태로 끝나거나 실행하지 못한 것을 `ScheduledJobRunner`에 결과로 돌려준다. 예외 종류는 Spring Batch step의 것까지 포함한 실패 예외에서 읽고, 없으면 종료 코드(예: `FAILED`)만 쓴다. 종료 설명에는 예외 메시지가 들어 있어 쓰지 않는다. 로그는 지금 자리에 그대로 두고 예외를 새로 던지지 않는다 |
| `StockRestoreKafkaEventProducer` | Kafka로 보내는 호출의 성공과 실패를 `SustainedFailureAlert`에 넘긴다. 메시지를 만들다 난 실패는 세지 않는다. 던지는 예외는 그대로 |
| `RedisLoginStore` | 저장소가 답하면 성공, `DataAccessException`이면 실패를 `SustainedFailureAlert`에 넘긴다. 던지는 예외는 그대로 |
| `ArchitectureRulesTest` | `@Scheduled` 메서드는 `ScheduledJobRunner`를 불러야 한다는 규칙과, application·domain·presentation은 `common.alert`에 의존하지 않는다는 규칙을 더한다 |
| `docs/conventions/package-structure.md` | Slack 예외의 위치, 스케줄러 예시, 규칙을 강제하는 곳 표를 위 배치에 맞춘다 |
| `docs/conventions/logging.md` | 로그 수준이 알림을 정하지 않는다는 것과 어떤 실패가 알림으로 가는지를 적는다 |

## 데이터 흐름

### 서버 오류

1. 예외 처리기가 ERROR로 남기는 예외를 요청 속성에 담는다. 503과 4xx에는 담지 않는다.
2. `ServerErrorAlertFilter`는 `TraceIdFilter` 바로 안쪽에 둔다. 요청이 끝나면 담긴 예외를 넘기고, 필터에서 전파된 예외는 잡아서 넘긴다. 주소는 method와 Spring이 고른 주소 틀이다. 틀이 없으면 "알 수 없음"이다.
3. `ServerErrorAlert`가 아래를 거른다.
   - `ErrorResponse`를 구현하고 상태가 4xx인 예외, `TypeMismatchException`(`ConversionNotSupportedException`은 서버 탓이라 거르지 않는다)
   - 원인 사슬에 `AsyncRequestNotUsableException`이나 톰캣의 `ClientAbortException`이 있는 예외. 메시지 문구("connection reset")로는 가르지 않는다. DB 연결이 끊긴 예외도 같은 문구를 가질 수 있다
4. 락 안에서 (예외 종류, 주소)별로 센다. 10분 묶음 구간이 열려 있지 않으면 열고 전용 스레드에 바로 보내기를 맡긴다.
5. 보내는 스레드는 모인 것을 꺼내 보내고 10분 뒤 자기를 다시 예약한다. 10분 뒤 모인 것이 없으면 구간을 닫는다.
6. 보내기가 실패하면 꺼낸 건수를 되돌려 넣고 ERROR를 하나 남긴다. 그사이 모인 것과 합칠 때 시각은 이른 쪽, traceId는 늦은 오류의 것을 남긴다.
7. 꺼내기, 비었는지 보고 구간 닫기, 되돌려 합치기는 세기와 같은 락 안에서 한다. Slack은 락 밖에서 부른다.

### 이어지는 실패

- `recordFailure(종류, 이름, 예외)`와 `recordSuccess(종류, 이름)`를 받는다. 예외 없이 끝난 실패는 예외 자리에 예외 종류나 종료 코드 문자열을 받는다. 이름마다 처음 실패한 시각, 마지막 예외 종류, 다음에 알릴 수 있는 시각을 메모리에 둔다. 정기 작업은 작업마다 이름이 있고, 재고 복구 메시지 보내기와 로그인 저장소는 종류마다 이름 하나로만 센다.
- 실패를 받으면: 처음이면 시각을 적는다. 처음 실패한 때부터 3분이 지났고 알릴 수 있는 시각이 됐으면, 같은 종류에서 실패가 이어지는 이름을 한 번만 실패한 것까지 모두 모아 보내기를 맡긴다. 맡기기 전에 모은 이름의 다음에 알릴 수 있는 시각을 1시간 뒤로 적어, 동시에 들어온 다른 실패가 또 맡기지 않게 한다. 알릴 때인지 보고 다음 시각을 적는 일은 한 락 안에서 한다.
- 보내기가 실패하면 모은 이름의 다음 시각을 1분 뒤로 고치고 ERROR를 하나 남긴다. 그사이 성공해 지워진 이름은 되살리지 않는다.
- 성공을 받으면 그 이름을 지운다.
- 3분, 1시간, 1분, 10분은 상수로 둔다.

### 문구

```
서버 오류가 났다
2026-12-23 10:01:00부터 99건
- 80건 POST /orders CannotCreateTransactionException(ConnectException)
- 19건 GET /orders/{orderId} NullPointerException
마지막 traceId: 5b1c…

정기 작업이 계속 실패한다
- 환불 발송: 2026-12-23 10:00:00부터, 마지막 예외 CannotCreateTransactionException(ConnectException)

재고 복구 메시지를 Kafka로 보내지 못한다
2026-12-23 10:00:00부터, 마지막 예외 ExecutionException(TimeoutException)

로그인 저장소에 닿지 못한다
2026-12-23 10:00:00부터, 마지막 예외 QueryTimeoutException(RedisCommandTimeoutException)
```

시각은 서버의 시간대로 적고, 그 시간대는 `Dockerfile`이 한국으로 고정한다. 서버 오류의 "부터"는 그 알림에 담긴 가장 이른 오류의 시각이다.
예외 종류를 적는 법은 `spec.md`의 "용어"를 따른다.

## 예외 및 실패 처리

- `ServerErrorAlert`와 `SustainedFailureAlert`의 기록 메서드는 예외를 던지지 않는다. 안에서 난 예외는 WARN으로 남긴다.
- 기존 다섯 알림은 지금처럼 부른 스레드에서 동기로 보내고 실패를 부른 쪽에 던진다. 통지 배치가 보낸 뒤에만 알린 시각을 남기는 규칙이 여기에 기댄다.
- 서버가 내려가면 아직 보내지 않은 묶음은 사라진다. 원인은 ERROR 로그에 있다.

## 테스트 포인트

- 단위: `ServerErrorAlert`·`SustainedFailureAlert`는 고정 `Clock`과 손으로 움직이는 실행기로 시각 경계(2분 59초·3분, 59분·1시간, 10분), 되돌려 넣기, 동시 기록을 본다.
- 슬라이스: 실제 예외 처리기와 필터를 띄워 틀린 요청 다섯 경우, 503, 처리되지 않은 예외의 응답과 알림을 본다.
- 가짜 Slack 서버(`FakeSlackWebhook`): 종류별 주소, 답하지 않는 Slack, 거절하는 Slack을 본다.
- 통합: DB 연결을 얻지 못하는 상태에서 실제 요청이 서버 오류 알림을 내는지 본다.
- 기동: 모든 주소 검사에서 빈 주소와 틀린 주소를 종류마다 넣어 출력에 주소가 없는지 본다.
