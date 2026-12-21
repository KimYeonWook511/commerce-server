# Step 1 — reject-malformed-webhook-url

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

모든 주소 검사(`payment.notification.slack.require-all-webhooks`)를 켠 프로필에서, Slack webhook 주소가 `plan.md` "구조 결정"의 형식 규칙 다섯 가지를 어기는 키가 있으면 서버가 기동하지 않게 한다. 오류 메시지와 기동 실패 보고에는 키 이름만 싣는다.

## 관련 문서

- `docs/spec-harness/specs/slack-webhook-url-format/spec.md` — 요구사항, Edge Cases, Clarifications
- `docs/spec-harness/specs/slack-webhook-url-format/scenarios.md` — 이 step이 테스트로 옮길 시나리오
- `docs/spec-harness/specs/slack-webhook-url-format/plan.md` — "구조 결정"
- `src/main/java/com/commerce/payment/infrastructure/notification/SlackNotificationProperties.java` — 지금 빈 주소를 검사하는 생성자
- `src/main/java/com/commerce/payment/infrastructure/notification/SlackWebhookClient.java` — 보낼 때 주소를 읽는 방식(`URI.create`)과 "주소 형식 오류"
- `src/test/java/com/commerce/payment/infrastructure/notification/SlackNotificationPropertiesTest.java` — 기존 기동 검사 테스트(`ApplicationContextRunner`)
- `src/test/java/com/commerce/payment/infrastructure/notification/FakeSlackWebhook.java` — http 주소의 가짜 Slack 서버
- `docs/conventions/testing.md` — 테스트 작성 규칙
- `docs/conventions/exception.md` — "공통 처리를 먼저 고른다"
- `docs/spec-harness/specs/slack-webhook-url-format/common-handling-checks.md` — spec에 없는 예외를 공통 처리로 두기로 했을 때 적는 곳

## 검증 대상

- SCN-001 형식이 맞는 주소면 기동한다 (FR-001, SC-002)
- SCN-002 형식이 틀린 주소면 기동하지 않고 그 키를 알린다 (FR-001, SC-001)
- SCN-003 기동 실패 메시지와 원인 사슬에 주소가 없다 (FR-002, SC-001)
- SCN-004 스킴의 대소문자는 가리지 않는다 (FR-001)
- SCN-005 검사를 통과한 주소는 보낼 때 형식 오류가 나지 않는다 (FR-001)
- SCN-006 빈 키만 있으면 지금처럼 기동하지 않는다 (FR-003)
- SCN-007 빈 키와 형식이 틀린 키를 한 번에 알린다 (FR-001, FR-003)
- SCN-008 모든 주소 검사를 끈 프로필은 형식을 보지 않는다 (FR-004)
- SCN-009 실제 기동 실패 보고에도 주소가 없다 (FR-002, SC-001)

## 구현 지시

1. 위 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오가 적은 값과 경계를 그대로 쓴다. 형식이 틀린 주소는 SCN-002에 적힌 경우를 모두 넣는다. 틀린 주소에도 비밀 값으로 볼 문자열을 넣어, 그 문자열이 메시지와 원인 사슬 어디에도 없는지 본다. SCN-005는 실제 Slack으로 나가지 않게 `127.0.0.1`과 `localhost`의 아무도 듣지 않는 포트로 보낸다.
2. SCN-009는 `ApplicationContextRunner`가 아니라 `SlackNotificationConfig`만 올린 `SpringApplication`을 실제로 기동해, Spring Boot의 기동 실패 보고까지 포함한 출력을 받아 확인한다(예: `OutputCaptureExtension`). DB가 필요 없으므로 `docker` 태그를 붙이지 않고 `./gradlew test`에서 돌게 한다. 설정은 `application.yml`이 기본값을 덮으므로 명령줄 인자처럼 우선순위가 높은 방법으로 넣는다. 보고에 형식이 틀린 키 이름이 있는지도 봐서, 형식 검사 때문에 기동이 실패했음을 확인한다.
3. `SlackNotificationProperties`의 생성자에서, 모든 주소 검사를 켰을 때 빈 키와 함께 형식이 틀린 키를 모은다. 형식 규칙은 `plan.md`의 "구조 결정" 표에 있는 다섯 가지이고, 그것만 검사한다. 규칙 5는 JDK와 같은 `javax.net.ssl.SNIHostName`을 만들어 보는 것으로 한다.
4. 빈 키나 형식이 틀린 키가 하나라도 있으면 하나의 예외로 기동을 막는다. 메시지에는 빈 키 목록과 형식이 틀린 키 목록을 키 이름으로만 싣는다.
5. 모든 주소 검사를 끄면 형식을 보지 않는다.
6. spec에 적히지 않은 예외 상황을 만나면 멈추고 `status: blocked`로 끝낸다. 공통 처리로 둘 수 있어 보여도 사용자에게 물어야 한다. 사용자가 공통 처리로 두기로 한 것은 `docs/spec-harness/specs/slack-webhook-url-format/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 형식 검사 중에 난 예외(`URI.create`, JDK 요청 생성 등)를 cause로 붙이거나, 그 메시지를 새 예외 메시지·로그에 싣는 것. 이유: 그 메시지에 입력한 주소나 호스트가 들어 있을 수 있다.
- 하지 마라: 테스트에서 실제 Slack 호스트(`hooks.slack.com`)로 보내는 것. 이유: 외부로 요청이 나가고, 연결 실패 대신 Slack의 응답이 와서 확인하려던 것이 가려진다.
- 하지 마라: 검사를 `Webhooks` 레코드나 별도 검증 빈으로 옮기는 것. 이유: 설정 묶음 전체의 생성자에서 실패해야 Spring Boot의 기동 실패 보고에 설정 값이 실리지 않는다고 확인했다. 자리를 옮기면 보고가 값을 실을 수 있다.
- 하지 마라: 주소의 앞뒤 공백·따옴표를 지우고 받아 주는 것. 이유: 운영자가 넣은 값과 서버가 쓰는 값이 달라진다. 지우지 않고 형식 오류로 막기로 정했다.
- 하지 마라: 호스트가 Slack(`hooks.slack.com`)인지 검사하는 것. 이유: 범위 밖으로 정했고, 기존 테스트는 `hooks.slack.example`을 쓴다.
- 하지 마라: 모든 주소 검사를 끈 프로필에서 형식을 보는 것. 이유: 로컬·테스트는 http 주소의 가짜 Slack 서버로 보낸다.
- 하지 마라: 테스트 이름·주석에 시나리오 ID(`SCN-###`)나 요구 ID(`FR-###`)를 남기는 것. 이유: 저장소 규칙(`CLAUDE.md` 핵심 규칙 4)이다.

## Acceptance Criteria

```bash
./gradlew test
```
