# Step 2 — profile-webhook-settings

## 목표

운영 프로필은 주소가 빈 알림 종류 키가 있으면 기동하지 않게 하고, 각 프로필이 주소를 환경 변수에서 읽게 한다.

## 관련 문서

- `docs/spec-harness/specs/ops-alert-slack/spec.md` — FR-004, FR-006, FR-007, FR-008
- `docs/spec-harness/specs/ops-alert-slack/scenarios.md` — SCN-011~014
- `docs/spec-harness/specs/ops-alert-slack/plan.md` — "구조 결정"의 설정·프로필·환경 변수 예시
- `docs/conventions/testing.md`
- `src/main/java/com/commerce/payment/infrastructure/notification/` — 이전 step이 만든 설정 클래스
- `src/test/java/com/commerce/payment/infrastructure/pg/toss/TossPropertiesTest.java` — "비어 있으면 서버가 뜨지 않는다"를 확인하는 방식
- `src/main/resources/application.yml`, `application-prod.yml`, `application-local.yml`
- `.env.prod.example`, `.env.local.example`

## 검증 대상

- SCN-011 운영 프로필에서 주소가 빈 키가 있으면 기동하지 않고, 오류 메시지에 키 이름은 있고 주소는 없다 (FR-007, FR-004, SC-004)
- SCN-012 운영 프로필에서 모든 키에 주소가 있으면 기동한다 (FR-007)
- SCN-013 운영이 아닌 프로필은 주소가 비어 있어도 기동한다 (FR-006, FR-007)
- SCN-014 각 키의 주소를 환경 변수에서 읽고, `.env.*.example`에는 변수 이름만 있다 (FR-004, FR-008, SC-004)

## 구현 지시

1. 위 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오가 적은 값(빈 키 `reconcile-backlog`, 빈 값과 공백뿐인 값 각각, 주소 경로의 `secret-token`)을 그대로 쓴다. "운영 프로필"은 운영 설정 파일이 켜는 검사 설정을 뜻한다. 검사 설정이 켜졌을 때와 꺼졌을 때의 기동을 각각 확인하고, `application-prod.yml`이 그 검사를 실제로 켜는지도 확인한다.
2. 설정에 운영 기동 검사 설정(`require-all-webhooks`)을 더한다. 켜져 있으면 두 키 중 주소가 빈 것(이전 step의 판정 메서드를 쓴다. 공백뿐인 값도 빈 것이다)을 모아 키 이름만 담은 예외로 기동을 막는다. 기본값은 꺼짐이다.
3. `application-prod.yml`은 검사를 켜고 두 주소를 `PROD_SLACK_WEBHOOK_MANUAL_REVIEW`·`PROD_SLACK_WEBHOOK_RECONCILE_BACKLOG`에서 읽는다. `application-local.yml`은 `LOCAL_SLACK_WEBHOOK_MANUAL_REVIEW`·`LOCAL_SLACK_WEBHOOK_RECONCILE_BACKLOG`에서 빈 기본값으로 읽는다. 테스트 프로필은 `application.yml` 기본값을 쓴다.
4. `.env.prod.example`·`.env.local.example`에 위 변수 이름만 더하고 값은 비운다. 기존 절처럼 한 줄 설명을 단다.
5. spec에 적히지 않은 예외 상황을 만나면 `docs/conventions/exception.md` "공통 처리를 먼저 고른다"를 따른다. 이 spec은 "적지 않은 예외는 공통 처리를 따르고 나중에 확인받는다"를 승인받지 않았으므로, 그런 상황이면 멈추고 `status: blocked`로 끝낸다. 공통 처리로 둔 것이 생기면 `docs/spec-harness/specs/ops-alert-slack/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: `.env.local`·`.env.prod`·`.env.sandbox`를 읽거나 고치는 것. 이유: 실제 비밀값이 들어 있다. 예시 파일만 고친다.
- 하지 마라: 기동 실패 메시지에 주소를 싣는 것. 이유: 주소는 비밀값이고 기동 실패 로그는 배포 로그에 그대로 남는다.
- 하지 마라: 운영이 아닌 프로필에서 검사를 켜는 것. 이유: 로컬·테스트는 주소 없이 WARN 로그로 대신 동작하기로 했다.
- 하지 마라: 시나리오·요구·완료 기준·ADR의 내부 식별자(`SCN-###`·`FR-###`·`SC-###`·`ADR-L#`)를 코드 주석·테스트 이름에 남기는 것. 이유: spec은 작업 후 아카이브되어 코드만 남았을 때 가리킬 곳이 없다.

## Acceptance Criteria

```bash
./gradlew test
grep -q '^PROD_SLACK_WEBHOOK_MANUAL_REVIEW=$' .env.prod.example
grep -q '^PROD_SLACK_WEBHOOK_RECONCILE_BACKLOG=$' .env.prod.example
grep -q '^LOCAL_SLACK_WEBHOOK_MANUAL_REVIEW=$' .env.local.example
grep -q '^LOCAL_SLACK_WEBHOOK_RECONCILE_BACKLOG=$' .env.local.example
```
