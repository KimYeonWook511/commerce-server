# 인프라 일시 장애는 503으로 답하고 예외의 상속은 새어 나갔을 때 맞는 답인지로 정한다

- Status: superseded by [20261203-pr437-infra-unavailable-503-inheritance](20261203-pr437-infra-unavailable-503-inheritance.md)
- Date: 2026-12-01

## Context

Redis가 잠깐 멈춘 것처럼 다시 시도할 수 있는 장애를 500으로 답하면 뜻이 맞지 않고, 도메인마다 전용 advice를 두면 같은 코드가 반복된다.

이 ADR은 인증 저장소 장애를 503 공통 예외로 처리하는 결정(→ PR#288)을 대체한다. 바뀐 것은 다음과 같다.

- 상속은 application이 잡아서 삼키느냐로 정했는데, 잡히지 않고 새어 나갔을 때 자동 응답이 맞는 답인지로 정한다(→ PR#362). 유일 제약용 전용 예외처럼 잡히면서도 자동 응답이 맞는 예외를 옛 기준이 설명하지 못했다.
- 끝단 핸들러가 503의 스택을 ERROR로 남겼는데, 남기지 않는다(→ PR#410). 503은 코드가 일부러 던지는 예상한 상황이다.
- Redis 장애를 잡아 DB 경로로 물러나는 자리가 3곳 이상이면 공통 베이스 예외를 다시 보기로 했는데, 자리가 늘어도 만들지 않는다(→ PR#305). 자리마다 자기 도메인의 전용 타입 하나만 잡아 묶을 일이 없다.

## Decision

인프라 일시 장애를 표현하는 `ErrorCategory.UNAVAILABLE`(→ 503 Service Unavailable)을 둔다.

refresh token 저장소 장애는 adapter가 `DataAccessException`을 잡아 `AuthException(REFRESH_STORE_UNAVAILABLE)`으로 변환해 던지고, `GlobalExceptionHandler`가 `CustomException`을 503으로 자동 매핑한다. 전용 예외 클래스와 도메인 전용 advice는 두지 않는다.

공통 인프라 장애 베이스 예외는 만들지 않는다. 잡는 자리가 늘어도 같다.

예외의 상속은 잡히지 않고 새어 나갔을 때 자동 응답이 맞는 답인지로 정한다. fallback을 위해 반드시 catch해야 하는 케이스(주문·결제의 멱등 저장소)는 자동 매핑을 피하는 전용 `RuntimeException` 타입을 유지하고, 대신할 경로가 없는 케이스(인증 저장소, 결제사 서킷 거절)는 공통 예외의 자동 매핑을 쓴다.

예외 처리기는 503을 ERROR로 남기지 않고, 장애를 알아챈 자리가 WARN으로 남긴다.

## Consequences

- 도메인이 늘어도 인프라 일시 장애용 advice를 새로 만들지 않는다. 대신할 경로가 없는 인프라 장애가 늘면 같은 방식을 쓴다.
- 503의 stack trace는 남지 않는다. `UNAVAILABLE` 오류 코드를 더할 때 그것을 알아챈 자리가 WARN을 남기는지 확인한다.
