# 인터뷰 기록 — 운영 기동 검사가 Slack webhook 주소 형식까지 본다 (#445)

- 일시: 2026-12-20 ~ 2026-12-21 / 기존 코드 수정
- 축 점수: 목표 1.0 · 제약 1.0 · 완료 기준 1.0 · 기존 맥락 1.0 → 모호함 0.00 (가중치 0.35·0.25·0.25·0.15)

## 찾은 것

- 원하는 결과: 운영 프로필에서 Slack webhook 주소가 https로 시작하는 절대 주소가 아니면 서버가 뜨지 않고, 그 오류 메시지에는 알림 종류 키 이름만 실린다. 지금은 비었는지만 봐서, `https://`가 빠지거나 따옴표가 섞인 주소로도 서버가 뜬 뒤 알림마다 "주소 형식 오류"로 실패하고 ERROR 로그만 남는다.
- 핵심 흐름: 운영 프로필 기동 → 설정 바인딩 때 알림 종류 키마다 주소를 검사 → 형식이 틀린 키가 있으면 키 이름을 담은 오류로 기동 실패.
- 만들지 않는 것:
  - Slack 속도 제한 대비(보내는 간격, 429 처리, `Retry-After` 읽기). 아래 근거에서 우리 서버가 낼 수 있는 가장 빠른 몰림에서도 거절이 없었다. 대가는 `adr.md`의 ADR-L2 "결과"에 있다.
  - DLT 다시 처리(#478), 결과 모르는 결제·환불의 시점(#458, #460), 알림 내용과 종류.

## 확정된 것

- 근거를 먼저 세운 뒤 범위를 정한다 → 문서·재현 테스트·실제 측정을 했다(아래 "근거").
- 실제 Slack 측정을 할지 → 한다. 사용자의 테스트 채널 webhook으로 했고 주소는 파일에서만 읽었다.
- 측정에서 429가 나오지 않았을 때 범위 → 주소 형식 검사만 한다(속도 제한 대비는 만들지 않는다).
- 근거를 어디에 남길지 → 이 작업의 spec 문서에 남겨 머지 때 `_archive`로 보관하고 PR 본문에 요약한다. 재현 테스트 파일은 남기지 않는다.
- 오류 메시지에 무엇을 싣나 → 설정 키 이름만. webhook 주소는 채널에 글을 올릴 수 있는 비밀 값이다(메인 세션 결정).

## 근거

### Slack 공식 문서

| 질문 | 원문 | URL |
| --- | --- | --- |
| 한도 | 표의 Incoming webhooks 행: "1 per second", "Short bursts >1 allowed." | https://docs.slack.dev/apis/web-api/rate-limits |
| 세는 단위 | "apps may post no more than one message per second per channel, whether a message is posted via chat.postMessage, an incoming webhook, or one of the many other ways to send messages in to Slack." | 같은 곳 |
| 몰림 | "We allow bursts over that limit for short periods. However, if your app continues to exceed its allowance over longer periods of time, we will begin rate limiting." / "Slack does not share precise burst limits externally, because these numbers are subject to change" | 같은 곳 |
| 429·Retry-After | "If you exceed a rate limit when using any of our HTTP-based APIs (including incoming webhooks), Slack will return a `HTTP 429 Too Many Requests` error, and a `Retry-After` HTTP header containing the number of seconds until you can retry." | 같은 곳 |
| 플랜 차이 | "All Slack plans receive the same rate limit tier for each method." | 같은 곳 |
| 무료 플랜 | "The free version of Slack restricts use for storage and spam, and you may be prevented from sending too many messages or files in a short period of time." 하루·월 단위 상한과 과금은 문서에 없다 | https://slack.com/help/articles/115002422943-Message-file-and-other-limits |

속도 제한용 오류 본문(`rate_limited` 등)은 문서에 없다.

### 우리 코드로 재현 (가짜 Slack)

- 실제 `NotifyPaymentUseCase`·`StockRestoreUnconfirmedAlertRecoverer`·`SlackNotificationAdapter`·`SlackWebhookClient`에, 마지막으로 받은 지 1초가 안 되면 429와 `Retry-After: 1`을 주는 가짜 서버를 붙였다. 다시 확인 뒤 알림은 `ResolveLookupUseCase.notifyAfterCommit`이 private이라 같은 어댑터 메서드를 같은 사유로 불렀다.
- 결과(3회 같음): 배치 100건 중 1건 수락·99건 429(약 170ms). 배치 도중의 다시 확인 뒤 알림과 재고 복구 미확인 알림은 429를 받았고, 부르는 쪽이 로그만 남기고 다시 보내지 않았다. 클라이언트는 `Retry-After`를 읽지 않는다.
- 한계: 가짜 서버는 몰림을 전혀 받아 주지 않아 실제 Slack보다 엄격하다. 보인 것은 "429가 오면 한 번만 보내는 알림이 사라진다"이고, 실제로 429가 오는지는 아래 측정으로 봤다.

### 실제 Slack 측정 (테스트 채널, 2026-12-21)

| | 1차 | 2차 |
| --- | --- | --- |
| 방식 | 하나씩, 건마다 새 연결 | 동시에 2개, 연결 재사용 (결제·환불 통지 배치가 함께 도는 경우) |
| 건수 | 100 | 200 |
| 걸린 시간 | 28.0초 | 23.0초 |
| 평균 속도 | 초당 3.6건 | 초당 8.7건 (어느 1초를 봐도 7~10건) |
| 응답 | 모두 200 `ok`, 429 없음 | 모두 200 `ok`, 429 없음 |
| 채널 | 1~100 모두 올라옴 | 보내기A·B 각 1~100, 전체 순번 1~200 모두 올라옴. 동시에 보낸 몇 건은 채널에 보이는 순서가 보낸 순서와 다름 |

- 연결을 재사용해도 한 건 응답에 약 0.21초가 걸려, 하나씩 보내는 배치 하나는 초당 약 4.5건보다 빨리 보낼 수 없다. 같은 주소로 동시에 보내는 배치는 둘이라 2차가 우리 서버의 가장 빠른 몰림과 거의 같다.
- 결론: 이슈가 가정한 "통지 배치가 몰아 보내면 대부분 거절된다"는 우리 규모에서 일어나지 않았다. 한 번, 한 채널의 측정이며 Slack은 몰림 허용량이 바뀔 수 있다고 적었다.

## 환경 전제

1. 사람(사용자·운영자)은 이 시스템이 주는 화면과 API로만 행동한다. DB를 직접 고치거나 서버를 직접 조작하는 것처럼 시스템 밖의 경로는 범위 밖이다. (플러그인 기본)
2. 운영자는 신뢰된 행위자다. 운영자의 실수는 이 시스템의 화면 안에서 일어나는 것만 다룬다. (플러그인 기본)
3. 외부 서비스는 문서에 적힌 대로 응답한다. 문서에 적힌 실패 응답과 타임아웃은 포함한다. 문서가 보장하지 않는 것은 전제가 아니다. (플러그인 기본)
4. 인프라 장애는 원인을 묻지 않고 결과만 본다. 멈췄던 서버가 늦게 깨어나는 것은 분 단위까지 전제 안이다. (플러그인 기본)
5. 운영자는 이 시스템의 관리자 화면 말고 결제사 상점관리자 화면에서도 결제의 승인 금액 전체나 일부를 직접 취소할 수 있다. (저장소 설정)
6. 운영자는 결제사의 결제 취소로만 구매자에게 돈을 돌려주고, 결제사를 거치지 않고 돈을 보내지 않는다. (저장소 설정)
7. 회원의 운영자 역할은 서버를 운영하는 사람이 API 밖에서 주거나 거두며, 역할이 바뀐 뒤 시스템이 어떻게 동작하는지는 범위 안에서 다룬다. (저장소 설정)
8. 결제사 상점관리자에는 결제수단으로 카드와 간편결제만 켜 두므로, 가상계좌처럼 입금을 기다린다는 결제사 응답은 오지 않는다. (저장소 설정)
- 선택 전제(외부 서비스 관리 화면에서 사람이 직접 바꾸는 것): Slack은 돈이 오가는 서비스가 아니라 고려하지 않는다. Slack 앱 설정에서 webhook을 지우거나 다시 만드는 일은 이 작업에서 다루지 않는다. (기본값)

## 드러난 가정

- 운영 서버의 webhook 주소는 환경 변수로 들어온다(`application-prod.yml`의 `PROD_SLACK_WEBHOOK_*`). 사람이 손으로 넣으므로 따옴표나 `https://` 누락 같은 실수가 생긴다.

## 남은 미확정

- 없음. 인터뷰 때 남긴 두 질문(형식이 맞다의 경계, 모든 주소 검사를 끈 프로필의 동작)은 `spec.md`의 Clarifications에서 정했다.

## 운영 정책에 맡김

- 없음
