# Slack 속도 제한 대비(보내는 간격, 429 처리)를 이번엔 두지 않는다

- Status: accepted
- Date: 2026-12-21

## Context

- Slack 문서는 Incoming Webhook을 채널당 초당 1건으로 적고, 짧은 몰림은 받아 주되 오래 넘치면 429와 `Retry-After`를 준다고 적는다(https://docs.slack.dev/apis/web-api/rate-limits). 몰림 허용량은 공개하지 않는다.
- 통지 배치(결제·환불)는 한 회차에 각각 최대 100건을 쉬지 않고 보내고 둘이 함께 돌 수 있다. 429를 받으면 한 번만 보내는 알림(다시 확인 뒤 알림, 재고 복구 미확인 알림)은 ERROR 로그만 남고 사라진다. 가짜 Slack 서버로 이 동작을 재현했다.

### 검토한 안

- 보내는 간격 두기: 측정에서 거절이 없어 간격 값을 정할 근거가 없다.
- 429를 받으면 통지 배치의 그 회차를 멈추기: 기다리는 코드 없이 한 번만 보내는 알림에 자리를 비워 주지만, 측정에서 일어나지 않은 일에 대한 코드다.

## Decision

- 보내는 간격, 429 처리, `Retry-After` 읽기를 두지 않는다.

### 근거

- 실제 Slack 테스트 채널에 우리 서버가 낼 수 있는 가장 빠른 몰림으로 보내도 모두 받아들였고 채널에 빠짐없이 올라왔다. 측정 방법과 값은 PR#483의 spec 기록 `docs/spec-harness/specs/_archive/pr-483-slack-webhook-url-format/interview.md`의 "근거"에 있다.

## Consequences

- Slack이 몰림 허용량을 줄여 429를 주기 시작하면 한 번만 보내는 알림은 ERROR 로그만 남는다. 그때는 이 측정을 다시 하고 대비를 정한다.
