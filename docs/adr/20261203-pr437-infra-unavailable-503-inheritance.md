# 인프라 일시 장애는 503으로 답하고, 그 예외의 상속은 새어 나갔을 때 맞는 답인지로 정한다

- Status: superseded by [20261205-pr439-login-store-unavailable-503](20261205-pr439-login-store-unavailable-503.md)
- Date: 2026-12-03

## Context

PR#431의 같은 제목 결정을 대체한다. 그 결정은 대신할 경로가 있어 반드시 잡아야 하는 예로 주문과 결제의 멱등 저장소를 들었다. 이번 작업에서 결제 시작의 Redis 선점을 지워(같은 작업의 결정 "결제 시작의 동시 도착은 Redis 선점 없이 DB 유일 제약으로 받는다") 그 예는 주문의 멱등 저장소만 남는다.

## Decision

- 인프라 일시 장애를 표현하는 `ErrorCategory.UNAVAILABLE`(→ 503 Service Unavailable)을 둔다.
- refresh token 저장소 장애는 adapter가 `DataAccessException`을 잡아 `AuthException(REFRESH_STORE_UNAVAILABLE)`으로 변환해 던지고, `GlobalExceptionHandler`가 `CustomException`을 503으로 자동 매핑한다. 전용 예외 클래스와 도메인 전용 advice는 두지 않는다.
- 공통 인프라 장애 베이스 예외는 만들지 않는다. 잡는 자리가 늘어도 같다.
- 도메인이 늘어도 인프라 일시 장애용 advice를 새로 만들지 않는다. 대신할 경로가 없는 인프라 장애가 늘면 같은 방식을 쓴다.
- 인프라 장애 예외의 상속도 잡히지 않고 새어 나갔을 때 자동 응답이 맞는 답인지로 정한다. fallback을 위해 반드시 catch해야 하는 케이스(주문의 멱등 저장소)는 자동 매핑을 피하는 전용 `RuntimeException` 타입을 유지하고, 대신할 경로가 없는 케이스(인증 저장소, 결제사 서킷 거절)는 공통 예외의 자동 매핑을 쓴다.
- 예외 처리기는 503을 ERROR로 남기지 않고, 장애를 알아챈 자리가 WARN으로 남긴다.

## Consequences

- `UNAVAILABLE` 오류 코드를 더할 때 그것을 알아챈 자리가 WARN을 남기는지 확인한다.
