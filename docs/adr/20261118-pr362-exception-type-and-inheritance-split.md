# 전용 예외 타입이 필요한지와 무엇을 상속할지는 따로 정한다

- Status: superseded by [20261203-pr437-exception-type-and-inheritance-split](20261203-pr437-exception-type-and-inheritance-split.md)
- Date: 2026-11-18

## Context

예외 처리 규약의 상속 전략 표는 "흐름이 삼키는 예외를 골라낼 수단이 없으면 `RuntimeException`을 직접 상속하는 전용 타입"으로 정하고, 그 예로 유일 제약 위반 가운데 하나를 골라내는 경우를 들었다. 그런데 실제로 유일 제약 위반을 골라내는 전용 예외(`DuplicateRefundRequestException`·`DuplicatePaymentAttemptException`)는 도메인 공통 예외(`CustomException` 계열)를 상속한다. 결제 쪽은 잡히지 않고 그대로 전파돼 409가 되는 것이 맞는 답이기 때문이다. `RuntimeException`을 직접 상속하는 것은 Redis 멱등 저장소 장애 예외처럼, 반드시 잡혀서 DB 경로로 물러나야 하고 자동 응답이 되면 안 되는 경우뿐이었다. 표가 "전용 타입이 필요한가"와 "무엇을 상속하나"를 한 줄에 묶어 실제 코드를 설명하지 못했다.

## Decision

**전용 예외 타입은 오류 코드로 골라낼 수 없을 때만 만든다.** 기술 예외가 하나로 뭉쳐 와서 타입 말고는 그 하나를 집을 방법이 없을 때다. 이는 기존 결정(가드 거부는 오류 코드로 골라내므로 전용 타입을 만들지 않는다)과 같은 기준이다.

**상속은 잡히지 않고 새어 나갔을 때 자동 응답이 맞는 답인지로 정한다.** 맞는 답이면 `CustomException` 계열로, 반드시 잡혀서 삼켜져야 하고 자동 응답이 되면 안 되면 `RuntimeException`을 직접 상속한다.

## Consequences

- 지금 코드의 예외 타입들이 규약과 맞는다. 유일 제약용 전용 예외는 첫 질문에서 전용 타입이 되고 두 번째 질문에서 `CustomException` 계열이 된다.
- 새 예외를 만들 때 두 질문을 차례로 답해야 한다. 전용 타입이 필요하다는 이유만으로 `RuntimeException`을 직접 상속하지 않는다.
- `RuntimeException`을 직접 상속한 예외가 실수로 새어 나가면 자동 응답 대신 일반 500이 된다. 그런 예외는 잡는 자리가 반드시 있어야 하므로 리뷰에서 그 자리를 확인한다.
