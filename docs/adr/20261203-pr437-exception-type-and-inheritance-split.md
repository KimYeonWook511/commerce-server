# 전용 예외 타입이 필요한지와 무엇을 상속할지는 따로 정한다

- Status: superseded by [20261205-pr446-exception-type-split-with-slack-exception](20261205-pr446-exception-type-split-with-slack-exception.md)
- Date: 2026-12-03

## Context

PR#362의 같은 제목 결정을 대체한다. 그 결정은 유일 제약용 전용 예외가 `CustomException` 계열이 된다고 적었다. 이번 작업에서 결제 시작의 유일 제약 예외는 결제 시작 usecase가 언제나 잡아 다시 판정하게 되어 `RuntimeException`을 직접 상속한다(같은 작업의 결정 "결제 시작의 동시 도착은 Redis 선점 없이 DB 유일 제약으로 받는다").

같은 주제인 PR#326의 "흐름이 삼키는 실패라도 골라낼 수단이 있으면 전용 예외 타입을 만들지 않는다"도 함께 대체한다. 그 결정이 다룬 가드와 오류 코드, 그것을 삼키던 세 자리는 환불을 확정하는 코드와 함께 사라졌고, 남은 기준은 아래 첫 줄과 같다.

## Decision

- **전용 예외 타입은 오류 코드로 골라낼 수 없을 때만 만든다.** 기술 예외가 하나로 뭉쳐 와서 타입 말고는 그 하나를 집을 방법이 없을 때다. 흐름이 삼키는 실패라도 오류 코드로 골라낼 수 있으면 전용 타입을 만들지 않는다.
- **상속은 잡히지 않고 새어 나갔을 때 자동 응답이 맞는 답인지로 정한다.** 맞는 답이면 `CustomException` 계열로, 반드시 잡혀서 삼켜져야 하고 자동 응답이 되면 안 되면 `RuntimeException`을 직접 상속한다.
- 환불 요청 멱등키의 유일 제약 예외는 새어 나가도 회원에게 맞는 답이라 `CustomException` 계열이다. 결제 시작의 `DuplicatePaymentAttemptException`은 언제나 잡혀 다시 판정되어야 하므로 `RuntimeException`을 직접 상속한다.

## Consequences

- 새 예외를 만들 때 두 질문을 차례로 답해야 한다. 전용 타입이 필요하다는 이유만으로 `RuntimeException`을 직접 상속하지 않는다.
- `RuntimeException`을 직접 상속한 예외가 실수로 새어 나가면 자동 응답 대신 일반 500이 된다. 그런 예외는 잡는 자리가 반드시 있어야 하므로 리뷰에서 그 자리를 확인한다.
