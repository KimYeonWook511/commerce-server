# 도메인 예외는 의미 분류 8개 중 하나를 들고 HTTP 상태는 HTTP 경계가 정한다

- Status: accepted
- Date: 2026-12-01

## Context

도메인의 오류 코드가 `HttpStatus`를 들면 도메인이 HTTP를 알게 되어, 나중에 모듈을 나눌 때 web 의존이 샌다.

이 ADR은 도메인 예외가 의미 분류를 드는 결정(→ PR#282)을 대체한다. 그 결정의 분류는 당시 응답 상태를 보존하는 7개였는데, 인프라 일시 장애를 500이 아닌 503으로 답하려고 `UNAVAILABLE`이 더해졌고 도메인 전용 `AuthExceptionHandler`는 없어졌다(→ PR#288).

## Decision

- `ErrorCode`는 `HttpStatus` 대신 **의미 분류 `ErrorCategory`**를 든다(`getStatus()` → `getCategory()`). 도메인 예외는 상태코드를 모른다(transport 무지).
- **카테고리 → HttpStatus 매핑은 HTTP를 아는 경계가 소유한다** — `ErrorCategoryHttpStatus.of(...)`를 `GlobalExceptionHandler`·인증 필터·인가 인터셉터에서만 호출한다. 매핑은 default 없는 `switch`로 카테고리 누락을 컴파일 타임에 막는다.
- 분류는 8개다: `INVALID`(400)·`UNAUTHORIZED`(401)·`FORBIDDEN`(403)·`NOT_FOUND`(404)·`CONFLICT`(409)·`UPSTREAM_ERROR`(502)·`UNAVAILABLE`(503)·`INTERNAL`(500). 각 카테고리는 "없음/금지/상류 장애" 등 진짜 의미 분류라 상태코드 별칭이 아니다.
- ArchUnit이 domain의 `org.springframework.http`·`org.springframework.web` 의존을 금지해 강제한다.

## Consequences

- 상태 코드를 정하는 곳이 매핑 하나에 모인다. 새 상태가 필요하면 분류를 더하고 매핑을 채워야 컴파일된다.
- `UPSTREAM_ERROR`를 쓰는 오류 코드는 지금 없다. 결제 모델을 바꾸며(→ PR#305) 502로 답하던 코드가 없어졌다.
