# Plan: ops-alert-slack

> 이 문서는 **이 spec의 총괄 설계서**다. "무엇을·왜"(spec.md)를 받아 "어떻게 만들 것인가"를 정한다.

- 상태: Draft

---

## Summary

- `NotificationPort`의 구현을 로그 한 줄에서 Slack Incoming Webhook 전송으로 바꾼다.
- 결제 도메인의 알림 구현 자리에 어댑터·webhook 클라이언트·전송 실패 예외·설정을 두고, 부르는 네 자리는 고치지 않는다. 실패는 예외로 알리고 부르는 쪽이 지금처럼 다룬다.

## 기술 맥락

- **스택**: 이 저장소의 규칙 문서를 따른다.
- **새 의존성**: 라이브러리 없음. 외부 서비스로 Slack Incoming Webhook이 생긴다. HTTP 호출은 결제사 클라이언트와 같은 `RestClient` + `JdkClientHttpRequestFactory`로 한다.
- **성능·제약**: 연결 2초, 읽기 3초. 회원 결제 응답 지연은 `spec.md` FR-003의 상한(기본값 5초, 이상 징후일 때만), 통지 배치 한 회차 최악의 경우 약 8분.
- **규모·범위**: 알림은 10분 주기 통지 배치 두 개와 대사 밀림, 회원 흐름의 이상 징후에서만 나간다.
- **미해결 기술 선택**: 없음

## 원칙 점검

- **위험영역 점검**: 결제·환불 흐름이 부르는 알림이다. 회원 결제 요청 안의 알림 지연을 막는 방법은 `spec.md` Clarifications에서 확정했다(동기 + 짧은 제한 시간). 결제 상태·트랜잭션 코드는 바꾸지 않는다.
- **트랜잭션 경계 점검**: 부르는 네 자리 모두 트랜잭션 밖에서 알림을 부른다(통지 배치는 보낸 뒤 시각을 별도 트랜잭션으로 남기고, 다시 확인은 커밋 뒤에 부른다). 이 작업은 그 자리를 바꾸지 않는다.
- **참조 규약**
  - `package-structure.md`: 구현은 `payment/infrastructure/notification/`, 기술 클라이언트 설정도 그 기술을 쓰는 `infrastructure/` 아래에 둔다. 위반 없음.
  - `exception.md` "전용 예외 타입이 필요한가": 골라 잡는 곳이 없는데 전용 타입을 만든다. 사용자 결정으로 아래 "복잡도·예외 기록"에 남긴다. 상속은 `RuntimeException` 직접이다. 부르는 쪽이 모두 잡아 HTTP로 새어 나가지 않는다.
  - `logging.md`: 주소가 빈 키는 WARN, 실패는 부르는 쪽이 지금처럼 ERROR로 남긴다. 성공 INFO는 규칙에 없는 것이라 아래 "복잡도·예외 기록"에 남긴다. 주소는 코드에서 어디에도 싣지 않는다. Logback 마스킹 패턴에는 넣지 않는다 — `RestClient`는 DEBUG에서도 요청 주소를 로그로 남기지 않는다.
  - `testing.md`: 어댑터 테스트는 가짜 HTTP 서버로 한다. 실제 webhook은 쓰지 않는다.
  - ddd 검사(도메인 의존 방향 등): 도메인·application은 바꾸지 않는다. 위반 없음.

## 구조 결정

```
payment/infrastructure/notification/
├── SlackNotificationAdapter         # NotificationPort 구현. 문구를 만들고 키로 주소를 찾아 보낸다
├── SlackWebhookClient               # 주소로 {"text": ...}를 POST. 실패를 SlackWebhookException으로 바꾼다
├── SlackWebhookException            # 키·상태 코드 또는 원인 예외 이름만 싣는다. cause 없음
├── SlackNotificationProperties      # payment.notification.slack.* (키별 주소, 제한 시간, 운영 기동 검사)
└── SlackNotificationConfig          # 설정 등록과 RestClient 빈
(LogNotificationAdapter 삭제)
```

- **어댑터**: 수동 검토는 `manual-review`, 대사 밀림은 `reconcile-backlog` 키로 보낸다. 주소가 비어 있으면 보내지 않고 키와 문구를 WARN으로 남긴다. 보내고 나면 키와 알림 값을 INFO로 남긴다.
- **클라이언트**: `RestClientResponseException`(2xx가 아닌 응답)은 상태 코드로, 그 밖의 `RestClientException`은 가장 안쪽 원인 예외의 클래스 이름으로, 잘못된 주소 형식(`IllegalArgumentException`)은 주소 형식 오류라는 사실로 바꿔 던진다. 원래 예외는 메시지에 주소를 담으므로 cause로 붙이지 않는다.
- **설정**: 주소가 비어 있는지(값이 없거나 공백뿐) 판정하는 메서드를 하나 두고 어댑터와 기동 검사가 함께 쓴다. 생성할 때 `require-all-webhooks`가 켜져 있으면 두 키 중 주소가 빈 것을 모아 키 이름만 담아 `IllegalStateException`을 던진다. `toString`은 주소를 가린다.
- **프로필**: `application.yml`에 기본값(제한 시간, 두 키 빈 값, 검사 끔), `application-prod.yml`에 검사 켬과 `PROD_SLACK_WEBHOOK_*`, `application-local.yml`에 `LOCAL_SLACK_WEBHOOK_*`(빈 기본값). 테스트 프로필은 기본값을 쓴다.
- **환경 변수 예시**: `.env.prod.example`·`.env.local.example`에 변수 이름만 더한다.
- **부르는 쪽**: 고치지 않는다. 회원 결제 요청 안의 알림 실패 테스트만 `ApprovePaymentUseCaseIntegrationTest`에 더한다.

## 시나리오 충족 점검

| 시나리오 | 확인하는 곳 |
| --- | --- |
| SCN-001~004, SCN-010 | 어댑터·클라이언트 테스트(가짜 HTTP 서버, 새로 만든다) |
| SCN-005 | 설정 등록이 만든 클라이언트로 보내는 테스트(가짜 HTTP 서버) |
| SCN-006, SCN-007 | 기존 `NotifyPaymentUseCaseIntegrationTest`·`NotifyRefundUseCaseIntegrationTest`의 "전송이 실패하면 다음 주기에 다시 대상이 된다" |
| SCN-008 | 기존 `ReconcilePaymentUseCaseTest`의 대사 밀림 알림 실패 테스트 |
| SCN-009 | `ApprovePaymentUseCaseIntegrationTest`에 새로 더한다 |
| SCN-011~013 | 설정 바인딩 테스트(새로 만든다)와 `application-prod.yml`이 검사를 켜는지 읽는 테스트 |
| SCN-014 | 설정 바인딩 테스트와 `.env.*.example` 확인 |
| SCN-015 | `ArchitectureRulesTest`와 step1의 파일 검사. 새 클래스 위치는 리뷰에서 diff로 본다 |
| SCN-016 | 설정 바인딩 테스트 |

기존 테스트는 `NotificationPort`가 `IllegalStateException`을 던지게 한다. 부르는 쪽은 `RuntimeException`·`Exception`으로 잡으므로 전송 실패 예외로도 같은 결과이고, 그 테스트들은 고치지 않는다.

## 설계 문서 구성

- [ ] `architecture.md` — 위 "구조 결정"으로 충분해 따로 만들지 않는다
- [ ] `data-model.md` — 해당 없음
- [ ] `db-schema.md` — 해당 없음
- [ ] `api-spec.md` — 해당 없음
- [x] `adr.md`
- [ ] `research.md` — 해당 없음

Root Sync에서 `docs/architecture.md`의 알림 설명(주소를 알림 종류 키마다 받는 것, 코드 위치와 다른 도메인이 쓰게 되면 공통 자리로 옮긴다는 것 포함)과 ADR을 갱신한다.

## Phase 구성 *(필수)*

통합 지점이 한 번이라 나누지 않는다.

- **`1-main`**: Slack 구현·설정·프로필과 회원 흐름 알림 실패 테스트. 이 phase 끝에 "알림이 키별 주소로 나가고, 실패하면 주소 없는 예외가 나며, 운영 프로필은 주소 없이 기동하지 않고, 회원 결제 응답은 알림 실패에 흔들리지 않는다"가 검증된다.

## 복잡도·예외 기록

| 위반 항목 | 왜 필요한가 | 더 단순한 대안을 왜 못 쓰는가 |
| --- | --- | --- |
| `exception.md`의 "골라낼 수 없을 때만 전용 타입을 만든다"와 달리, 골라 잡는 곳이 없는 전용 예외 `SlackWebhookException`을 둔다 | 로그에서 타입 이름만으로 Slack 전송 실패를 가려낸다(사용자 결정). 이 경우만의 예외라는 것을 ADR-L3에 남겨 루트 ADR로 옮긴다 | `IllegalStateException`도 메시지로 원인을 드러내지만, 사용자가 타입으로 가르는 쪽을 골랐다 |
| `logging.md`의 INFO(상태 전환)·Infrastructure(실패·retry만)와 달리, 어댑터가 전송에 성공할 때마다 INFO 한 줄을 남긴다 | Slack에 실제로 나간 알림을 서버 로그로도 되짚는다(사용자 결정) | 성공을 남기지 않으면 Slack 채널 기록 말고는 보냈는지 확인할 곳이 없다 |
