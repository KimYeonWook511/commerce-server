# Step 1 — slack-notification-adapter

## 목표

`NotificationPort`의 구현을 로그 한 줄에서 Slack Incoming Webhook 전송으로 바꾼다. 알림 종류 키마다 주소를 찾아 `{"text": ...}`를 보내고, 실패하면 주소가 빠진 전용 예외를 던지며, 주소가 빈 키는 WARN 로그로 대신한다.

## 관련 문서

- `docs/spec-harness/specs/ops-alert-slack/spec.md` — FR-001, FR-002, FR-004, FR-005, FR-006, FR-008, FR-009, FR-010
- `docs/spec-harness/specs/ops-alert-slack/scenarios.md` — SCN-001~005, SCN-010, SCN-015, SCN-016
- `docs/spec-harness/specs/ops-alert-slack/plan.md` — "구조 결정"
- `docs/conventions/package-structure.md` — infrastructure 절
- `docs/conventions/exception.md` — "공통 처리를 먼저 고른다", "도메인 예외의 타입과 상속"
- `docs/conventions/logging.md` — 로그 레벨 기준, 민감 정보 마스킹
- `docs/conventions/testing.md` — Infrastructure 테스트 전략, 작성 규칙
- `src/main/java/com/commerce/payment/application/port/NotificationPort.java`
- `src/main/java/com/commerce/payment/infrastructure/notification/LogNotificationAdapter.java` — 지울 파일. 지금 로그에 남기는 값이 메시지에 담을 값이다
- `src/main/java/com/commerce/payment/infrastructure/pg/toss/TossClient.java`, `TossClientConfig.java`, `TossProperties.java` — `RestClient`·`JdkClientHttpRequestFactory`로 제한 시간을 거는 방식, 설정 등록, 비밀값을 가리는 `toString`
- `src/test/java/com/commerce/payment/infrastructure/pg/toss/TossPropertiesTest.java` — `ApplicationContextRunner`로 설정을 확인하는 방식
- `src/main/resources/application.yml`

## 검증 대상

- SCN-001 수동 검토 알림이 그 키의 주소로 `text` 한 건으로 나가고, 성공하면 주소 없는 INFO 로그가 남는다 (FR-001, FR-008, FR-010, SC-003, SC-004)
- SCN-002 대사 밀림 알림이 그 키의 주소로 `text` 한 건으로 나간다 (FR-001, FR-008, SC-003)
- SCN-003 2xx가 아닌 응답(400·404·500)이면 전송 실패 예외가 나고, 메시지에 키·상태 코드는 있고 주소는 없으며 cause가 없다 (FR-002, FR-004, SC-003, SC-004)
- SCN-004 연결하지 못하면 전송 실패 예외가 나고, 메시지에 가장 안쪽 원인 예외의 클래스 이름은 있고 주소는 없으며 cause가 없다 (FR-002, FR-004, SC-003, SC-004)
- SCN-005 읽기 제한 시간 안에 답하지 않으면 그 시간이 지난 뒤 전송 실패 예외가 난다 (FR-002, FR-005, SC-003)
- SCN-010 주소가 빈 키의 알림은 보내지 않고 문구를 WARN 로그로 남기며 예외 없이 끝난다 (FR-006)
- SCN-015 레이어 규칙 테스트가 통과하고 `LogNotificationAdapter`가 없다 (FR-009)
- SCN-016 아무 값도 주지 않으면 제한 시간은 연결 2초, 읽기 3초다 (FR-005)

## 구현 지시

1. 위 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오가 적은 값(주문 식별자 `10`, 결제 번호 `P-1`, 대상 수 `501`, 임계 `500`, 상태 코드 400·404·500, 주소 경로의 `secret-token`)을 그대로 쓴다. 가짜 webhook은 JDK `com.sun.net.httpserver.HttpServer`처럼 테스트 안에서 띄우는 로컬 서버로 만들고, 실제 Slack 주소를 쓰지 않는다. 로그는 실제로 남은 줄을 붙잡아 내용(키, 값, 주소 없음)을 확인한다. 읽기 제한 시간 시나리오는 클라이언트를 직접 만들지 않고 설정 등록이 만든 빈을 써서, 설정값이 실제로 걸리는지 함께 확인한다.
2. `payment/infrastructure/notification/`에 다음을 만든다. 이름은 `plan.md` "구조 결정"을 따른다.
   - 설정(`payment.notification.slack`): 알림 종류 키(`manual-review`, `reconcile-backlog`)별 주소, 연결·읽기 제한 시간. 주소가 비어 있는지(값이 없거나 공백뿐) 판정하는 메서드를 하나 둔다. `toString`은 주소를 가린다. 운영 기동 검사는 다음 step이 더한다.
   - webhook 클라이언트: 주소로 `POST`, `Content-Type: application/json`, 본문 `{"text": ...}`. 연결 제한 시간은 `HttpClient`에, 읽기 제한 시간은 `JdkClientHttpRequestFactory`에 건다. 2xx가 아닌 응답은 상태 코드로, 그 밖의 호출 실패는 가장 안쪽 원인 예외의 클래스 이름으로, 잘못된 주소 형식은 주소 형식 오류라는 사실로 전용 예외를 만들어 던진다. 메시지에 알림 종류 키를 싣는다.
   - 전용 예외: `RuntimeException`을 바로 상속한다. 주소가 담긴 원래 예외를 cause로 붙이지 않는다.
   - 어댑터(`NotificationPort` 구현): 수동 검토는 `manual-review`, 대사 밀림은 `reconcile-backlog` 키로 보낸다. 메시지는 지금 로그에 남기는 값을 담은 평문이다. 주소가 비어 있으면(설정의 판정 메서드를 쓴다) 보내지 않고 키와 문구를 WARN으로 남긴 뒤 정상으로 끝난다. 보내고 나면 키와 알림 값을 INFO 한 줄로 남긴다. 실패 예외는 잡지 않는다.
   - 설정 등록과 `RestClient` 빈.
3. `LogNotificationAdapter`를 지운다.
4. `application.yml`에 `payment.notification.slack` 기본값을 둔다: 연결 2초, 읽기 3초, 두 키의 주소는 빈 값. 값 옆에 한 줄로 이유를 적는다.
5. spec에 적히지 않은 예외 상황을 만나면 `docs/conventions/exception.md` "공통 처리를 먼저 고른다"를 따른다. 이 spec은 "적지 않은 예외는 공통 처리를 따르고 나중에 확인받는다"를 승인받지 않았으므로, 그런 상황이면 멈추고 `status: blocked`로 끝낸다. 공통 처리로 둔 것이 생기면 `docs/spec-harness/specs/ops-alert-slack/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: webhook 주소를 로그·예외 메시지·`toString`에 남기는 것. 이유: 주소 자체가 채널에 글을 올릴 수 있는 비밀값이다. `RestClient`의 연결 실패 예외는 메시지에 요청 주소를 싣는다.
- 하지 마라: 어댑터 안에서 전송 실패를 잡아 삼키거나 다시 보내는 것. 이유: 통지 배치는 실패를 받아야 통지 시각을 남기지 않고 다음 주기에 다시 보낸다.
- 하지 마라: `NotifyPaymentUseCase`·`NotifyRefundUseCase`·`ReconcilePaymentUseCase`·`ResolveLookupUseCase`를 고치는 것. 이유: 부르는 쪽의 실패 처리는 이미 맞고, 다른 작업이 같은 파일을 고치고 있어 머지 때 겹친다.
- 하지 마라: 프로필에 따라 다른 `NotificationPort` 구현을 고르는 것(`@Profile` 등). 이유: 구현을 하나로 두고 주소가 비어 있을 때의 동작으로 프로필 차이를 낸다고 정했다.
- 하지 마라: 테스트에서 실제 Slack webhook을 부르는 것. 이유: 비밀값이 필요하고 채널에 글이 올라간다.
- 하지 마라: 시나리오·요구·완료 기준·ADR의 내부 식별자(`SCN-###`·`FR-###`·`SC-###`·`ADR-L#`)를 코드 주석·테스트 이름에 남기는 것. 이유: spec은 작업 후 아카이브되어 코드만 남았을 때 가리킬 곳이 없다. 근거가 필요하면 문장으로 적는다.

## Acceptance Criteria

```bash
./gradlew test
# expect: 1
test -f src/main/java/com/commerce/payment/infrastructure/notification/LogNotificationAdapter.java
```
