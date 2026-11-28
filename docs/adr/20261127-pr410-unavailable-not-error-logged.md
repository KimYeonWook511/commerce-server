# 503 응답은 예외 처리기에서 ERROR로 남기지 않고, 장애를 알아챈 자리가 WARN으로 남긴다

- Status: accepted
- Date: 2026-11-27

## Context

`GlobalExceptionHandler`는 5xx 커스텀 예외마다 ERROR와 stack trace를 남겼다. 회원 승인 흐름에 서킷브레이커를 두면(→ PR#410의 서킷 ADR) 서킷이 열린 동안 승인 거절(503)이 초당 20건씩 나가, 3분이면 ERROR가 약 3,600건 쌓여 진짜 오류가 묻힌다.

이 서버에서 503(`UNAVAILABLE`)은 코드가 일부러 던질 때만 나가고, 예상 못 한 예외는 500(`INTERNAL`)으로 바뀐다. 5xx를 ERROR로 남기는 목적은 예상 못 한 버그를 추적하는 것인데, 503은 예상한 상황이라 그 목적에 들지 않는다. 서킷 거절 코드만 빼는 방법은 오류 코드마다 "로그 빼기" 표시가 필요하고, 같은 성격의 `AUTH-503-1`(Redis 장애)은 계속 쏟아져 고르지 않았다.

이 결정은 PR#288(인증 저장소 장애를 503으로 답한다)의 로그 분담("상세 스택은 끝단 핸들러가 ERROR로 한 번 남긴다")을 부분 대체한다. 인프라 일시 장애를 503으로 답한다는 그 ADR의 결정은 유지된다.

## Decision

- 예외 처리기는 커스텀 예외 중 `UNAVAILABLE`(503)을 ERROR로 남기지 않는다. 502 등 나머지 5xx는 지금처럼 ERROR와 stack trace로 남긴다.
- 무엇이 죽었는지는 그것을 알아챈 자리가 WARN으로 남긴다. 결제사는 서킷 열림 WARN, Redis는 `RedisRefreshTokenStore`의 WARN이다. 장애 동안 요청마다 같은 원인이라 이 WARN은 stack trace 없이 예외 메시지만 싣는다.
- 규칙 본문은 `docs/conventions/logging.md` 3장 표의 Infrastructure 칸에 둔다.

## Consequences

- 결제사·Redis 장애 동안 ERROR가 쌓이지 않는다. 부하 측정에서 서킷이 열린 3분 동안 서버 ERROR 로그는 0건이었다.
- Redis 장애의 원인 예외 사슬과 stack trace는 어디에도 남지 않는다. 연결 실패처럼 흔한 원인은 메시지로 알 수 있지만, 직렬화 오류나 클러스터 설정 오류처럼 드문 원인은 찾기 어려울 수 있다.
- 앞으로 `UNAVAILABLE` 오류 코드를 더할 때는 그 원인을 알아챈 자리가 WARN을 남기는지 확인해야 한다. 남기지 않으면 그 장애는 로그에 전혀 보이지 않는다.
