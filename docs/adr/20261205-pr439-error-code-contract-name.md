# 응답의 오류 코드는 계약 이름이고 원인은 enum 상수 이름으로 로그에서 가른다

- Status: accepted
- Date: 2026-12-05

## Context

공통 오류 코드는 이미 계약 이름(`INVALID_REQUEST`·`UNAUTHORIZED`·`FORBIDDEN`·`INTERNAL_ERROR`)이었고, 회원·인증 코드는 `도메인-HTTP상태-번호`였다. 기능 spec은 뜻이 드러나는 이름을 쓰고, 계약에 따로 이름이 없는 서버 오류는 `INTERNAL_ERROR` 하나로 답하게 한다. 예외 처리기가 분류 `INTERNAL`을 모두 `INTERNAL_ERROR`로 바꾸는 안은 `MEMBER_CREATED_WITHOUT_LOGIN`처럼 500이면서 이름이 다른 계약 코드를 낼 수 없어 택하지 않았다.

## Decision

- `ErrorCode.getCode()`는 응답 `code` 그대로다. 원인이 여럿인 서버 오류는 enum 상수를 나눠 두고 같은 `INTERNAL_ERROR` 코드를 준다.
- 예외 처리기의 로그는 enum 상수 이름을 남긴다.

## Consequences

- 응답과 로그가 한 값에서 나와 따로 매핑할 표가 없다.
- 회원·인증 코드가 계약 이름으로 바뀐다. 다른 도메인의 고유 코드는 그 기능을 맞추는 작업이 바꾼다.
