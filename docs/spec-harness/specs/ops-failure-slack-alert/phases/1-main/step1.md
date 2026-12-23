# Step 1 — slack-address-per-alert-kind

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

Slack 보내기를 결제 모듈에서 `common.alert`로 옮기고, 알림 종류 아홉마다 Slack 주소를 따로 받는다. 기존 다섯 알림이 각자의 종류로 나간다.

## 관련 문서

- `docs/spec-harness/specs/ops-failure-slack-alert/spec.md` — 용어, 요구사항, Edge Cases
- `docs/spec-harness/specs/ops-failure-slack-alert/scenarios.md` — 이 step이 테스트로 옮길 시나리오
- `docs/spec-harness/specs/ops-failure-slack-alert/architecture.md` — 클래스 책임, 데이터 흐름, 문구
- `docs/conventions/testing.md` — 테스트 작성 규칙과 태그
- `src/main/java/com/commerce/payment/infrastructure/notification/` — 옮길 코드와 문구
- `src/test/java/com/commerce/payment/infrastructure/notification/` — 함께 옮길 테스트와 가짜 Slack 서버
- `docs/adr/20261221-pr483-slack-webhook-check-in-properties-constructor.md` — 검사를 설정 묶음의 생성자에 두는 이유
- `src/main/resources/application.yml`, `application-local.yml`, `application-prod.yml`, `.env.local.example`, `.env.prod.example`

## 검증 대상

- SCN-015 알림마다 자기 종류의 주소로 간다 (FR-007) — `SlackAlertSender`는 아홉 종류로, 알림은 기존 다섯 가지로 확인한다. 새 알림 넷은 그것을 만드는 step이 확인한다
- SCN-016 모든 종류에 같은 주소를 넣어도 기동하고 한 곳으로 모인다 (FR-007, FR-008, SC-003)
- SCN-020 주소가 빈 종류가 있으면 운영 프로필이 기동하지 않는다 (FR-008, SC-003)
- SCN-021 주소가 빈 종류는 WARN 로그로 대신한다 (FR-008) — `SlackAlertSender`로 확인한다

## 구현 지시

1. 위 "검증 대상"의 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오가 적은 값과 경계를 그대로 쓴다.
2. `architecture.md`의 "변경 대상"대로 `OpsAlertKind`와 `common.alert.slack`의 설정·클라이언트·예외·보내기를 만든다. 지금 클래스를 옮기고 동작은 그대로 둔다. 옛 클래스와 옛 설정 접두사는 남기지 않는다.
3. 설정 접두사는 `ops-alert.slack`이다. 종류마다의 주소, 제한 시간(연결 2초, 읽기 3초), 모든 주소 검사를 켤지를 받는다. 검사 규칙과 메시지는 지금 것을 아홉 종류로 넓힌다.
4. 결제 adapter는 `NotificationPort`만 구현하고, `StockRestoreAlertPort`는 `outbox.stock.infrastructure.notification`의 새 adapter가 구현한다. 문구와 INFO 로그는 그대로 두고 종류만 `architecture.md`의 표대로 나눈다.
5. 프로필 설정 파일과 `.env.*.example`에 아홉 환경변수를 넣는다. 예시 파일에는 알림마다 무엇을 알리는지 한 줄씩 적고, 같은 주소를 넣으면 한 채널로 모인다는 것과 비었을 때의 동작을 적는다. 채널 이름은 적지 않는다.
6. 기존 테스트를 옮긴 자리에 맞춘다. 실제 기동 실패 보고에 주소가 없는지 보는 테스트는 아홉 종류로 넓힌다.
7. application·domain·presentation이 `com.commerce.common.alert`에 의존하면 실패하는 규칙을 `ArchitectureRulesTest`에 더한다.
8. `docs/conventions/package-structure.md`의 "예외를 어느 레이어에 두나" 표에서 Slack 예외를 `common.alert.slack`에 두는 것으로 고치고, "규칙을 강제하는 곳" 표에 `common.alert` 의존 금지 규칙을 더한다.
9. spec에 적히지 않은 예외 상황을 만나면 멈추고 `status: blocked`로 끝낸다. 사용자가 공통 처리로 두기로 한 것은 `docs/spec-harness/specs/ops-failure-slack-alert/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: 기존 다섯 알림을 비동기로 바꾸거나 실패를 삼키는 것. 이유: 통지 배치는 보내는 데 성공한 뒤에만 알린 시각을 남긴다.
- 하지 마라: 주소 검사를 설정 묶음의 생성자 밖으로 옮기는 것. 이유: 기동 실패 보고에 주소가 실릴 수 있다.
- 하지 마라: 설정 묶음을 문자열로 찍을 때나 바인딩 오류에 주소가 나오게 두는 것. 이유: webhook 주소는 채널에 글을 올릴 수 있는 비밀값이다.
- 하지 마라: `.env.local`·`.env.prod`를 열거나 고치는 것. 이유: 실제 비밀값이 들어 있다. 예시 파일만 고친다.
- 하지 마라: 실제 Slack 호스트로 보내는 테스트를 쓰는 것. 이유: 외부로 요청이 나간다.
- 하지 마라: 테스트 이름·주석·코드에 시나리오 ID(`SCN-###`)나 요구 ID(`FR-###`)를 남기는 것. 이유: 저장소 규칙(`CLAUDE.md` 핵심 규칙 4)이다.

## Acceptance Criteria

```bash
./gradlew test
# expect: 1
grep -rq "payment.notification.slack" src
```
