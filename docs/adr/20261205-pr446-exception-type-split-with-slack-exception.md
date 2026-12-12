# 전용 예외 타입이 필요한지와 무엇을 상속할지는 따로 정하고, Slack 전송 실패만 기준 밖에서 전용 타입으로 던진다

- Status: superseded by [20261212-pr454-order-cancel-contention-redecide](20261212-pr454-order-cancel-contention-redecide.md)
- Date: 2026-12-05
- 대체 설명: 환불 요청 멱등키의 유일 제약 예외가 `RuntimeException`을 직접 상속한다.

## Context

- 운영자 알림을 Slack으로 보내면서 전송 실패를 던질 예외가 필요해졌다. Slack 전송 실패를 골라 잡는 곳은 없다. 부르는 네 자리는 모두 `RuntimeException`이나 `Exception`으로 잡아 로그로 남긴다.
- 그래서 지금 기준(PR#437 "전용 예외 타입이 필요한지와 무엇을 상속할지는 따로 정한다")대로면 전용 타입을 만들지 않는다. 그런데 로그에서 Slack 전송 실패를 타입 이름으로 가려내려고 전용 타입을 두기로 해, "오류 코드로 골라낼 수 없을 때만 만든다"가 이 한 곳에서 지켜지지 않는다. 그 결정을 대체하고 나머지 기준은 그대로 옮긴다.

### 검토한 안

- 공통 처리(`IllegalStateException`)로 던지기: 기준과 맞고 메시지로 원인을 드러낼 수 있지만, 로그에서 Slack 실패를 타입 이름으로 가려낼 수 없다.

## Decision

- 전용 예외 타입이 필요한지와 무엇을 상속할지는 따로 정한다.
- **전용 예외 타입은 오류 코드로 골라낼 수 없을 때만 만든다.** 기술 예외가 하나로 뭉쳐 와서 타입 말고는 그 하나를 집을 방법이 없을 때다. 흐름이 삼키는 실패라도 오류 코드로 골라낼 수 있으면 전용 타입을 만들지 않는다.
- 위 기준을 따르지 않는 것은 Slack 전송 실패 하나다. 로그에서 타입 이름으로 가려내려고 전용 예외 `SlackWebhookException`으로 던진다. 다른 곳의 선례로 삼지 않고, `docs/conventions/exception.md`는 바꾸지 않는다.
- **상속은 잡히지 않고 새어 나갔을 때 자동 응답이 맞는 답인지로 정한다.** 맞는 답이면 `CustomException` 계열로, 반드시 잡혀서 삼켜져야 하고 자동 응답이 되면 안 되면 `RuntimeException`을 직접 상속한다.
- 환불 요청 멱등키의 유일 제약 예외는 새어 나가도 회원에게 맞는 답이라 `CustomException` 계열이다. 결제 시작의 `DuplicatePaymentAttemptException`은 언제나 잡혀 다시 판정되어야 하므로 `RuntimeException`을 직접 상속한다. `SlackWebhookException`은 부르는 자리가 모두 잡아 로그로 남겨야 하므로 `RuntimeException`을 직접 상속한다.
- 새 예외를 만들 때 전용 타입이 필요한가, 무엇을 상속하나 두 질문을 차례로 답해야 한다. 전용 타입이 필요하다는 이유만으로 `RuntimeException`을 직접 상속하지 않는다.
- `RuntimeException`을 직접 상속한 예외는 잡는 자리가 반드시 있어야 하므로 리뷰에서 그 자리를 확인한다.

### 근거

- 로그에서 타입 이름만으로 Slack 전송 실패를 가려낸다.
- 부르는 쪽이 모두 넓게 잡으므로 동작은 공통 처리와 같다.

## Consequences

- 골라 잡는 곳이 없는 전용 타입이 하나 생긴다. 다른 채널을 붙일 때 이 결정을 따라 전용 타입을 만들지는 그때 `exception.md` 기준으로 다시 정한다.
- `RuntimeException`을 직접 상속한 예외가 실수로 새어 나가면 자동 응답 대신 일반 500이 된다.
