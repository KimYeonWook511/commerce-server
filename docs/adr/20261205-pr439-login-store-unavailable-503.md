# 인프라 일시 장애는 503으로 답하고, 계약이 다른 응답을 정한 경로만 잡아 바꾼다

- Status: superseded by [20261219-pr476-infra-unavailable-503](20261219-pr476-infra-unavailable-503.md)
- Date: 2026-12-05

## Context

PR#431의 결정 "인증 토큰의 Redis 저장·조회가 실패하면 즉시 503으로 실패시킨다"와 PR#437의 결정 "인프라 일시 장애는 503으로 답하고, 그 예외의 상속은 새어 나갔을 때 맞는 답인지로 정한다"를 대체한다. 두 결정에서 인증 저장소(Redis) 장애는 가입을 포함해 모든 경로에서 잡지 않고 503으로 자동 매핑했다. 기능 spec은 로그인·재발급·로그아웃을 `LOGIN_UNAVAILABLE`(503)로, 회원이 생긴 뒤 로그인을 만들지 못한 가입을 `MEMBER_CREATED_WITHOUT_LOGIN`(500)으로 답하게 한다. 장애도 500 `INTERNAL_ERROR`로 답하는 안은 웹이 잠시 뒤 다시 시도할 장애와 다른 처리 실패를 가르지 못해 택하지 않았다.

## Decision

- 인프라 일시 장애를 표현하는 `ErrorCategory.UNAVAILABLE`(→ 503 Service Unavailable)을 둔다.
- 로그인 저장소 장애는 adapter가 `DataAccessException`을 잡아 `AuthException(LOGIN_UNAVAILABLE)`으로 변환해 던지고, `GlobalExceptionHandler`가 `CustomException`을 503으로 자동 매핑한다. 전용 예외 클래스와 도메인 전용 advice는 두지 않는다.
- Redis 저장/조회가 실패하면 삼키지 않고 `AuthException(LOGIN_UNAVAILABLE)`(503)을 던진다. Redis 장애 시 신규 로그인이 일시적으로 불가하고, 가입은 회원만 만들어지고 로그인은 만들어지지 않는다.
- 공통 인프라 장애 베이스 예외는 만들지 않는다. 잡는 자리가 늘어도 같다.
- 도메인이 늘어도 인프라 일시 장애용 advice를 새로 만들지 않는다. 대신할 경로가 없는 인프라 장애가 늘면 같은 방식을 쓴다.
- 인프라 장애 예외의 상속도 잡히지 않고 새어 나갔을 때 자동 응답이 맞는 답인지로 정한다. fallback을 위해 반드시 catch해야 하는 케이스(주문의 멱등 저장소)는 자동 매핑을 피하는 전용 `RuntimeException` 타입을 유지하고, 대신할 경로가 없는 케이스(인증 저장소, 결제사 서킷 거절)는 공통 예외의 자동 매핑을 쓴다.
- 대신할 경로가 없어도 계약이 그 경로에 다른 응답을 정했으면 그 `CustomException`을 잡아 계약의 응답으로 바꾸고 원인을 cause에 싣는다. 지금은 가입 하나다(→ "가입에서 회원이 커밋된 뒤 로그인을 만들지 못하면 `MEMBER_CREATED_WITHOUT_LOGIN`으로 답한다").
- 예외 처리기는 503을 ERROR로 남기지 않고, 장애를 알아챈 자리가 WARN으로 남긴다.
- 재발급도 Redis 장애 동안 실패한다. 유효한 access token을 가진 회원은 영향받지 않는다.
- Redis가 단일 장애점이다. Sentinel이나 Cluster 구성은 아직 하지 않았다.
- `UNAVAILABLE` 오류 코드를 더할 때 그것을 알아챈 자리가 WARN을 남기는지 확인한다.

## Consequences

- 로그인 상태와 전이 규칙이 Redis에만 있어 Redis가 멈추면 로그인·재발급·로그아웃이 모두 503이다.
- 503을 받았어도 Redis가 명령을 실행했을 수 있다. 그 결과는 기능 spec Edge Cases를 따른다.
- 가입만 Redis 장애 동안 요청마다 ERROR가 원인 예외 사슬과 함께 하나씩 남는다.
