# Step 1 — common-error-code-names

## 목표

모든 API의 공통 오류 코드를 계약 이름(`INVALID_REQUEST`·`UNAUTHORIZED`·`FORBIDDEN`·`INTERNAL_ERROR`)으로 바꾸고, 서버 오류의 로그가 enum 상수 이름으로 원인을 가르게 한다. 응답 코드 문자열 말고는 상태 코드와 흐름이 그대로다.

## 관련 문서

- `docs/spec-harness/implementations/member-f03-v5/architecture.md` — "오류 코드" 표의 phase 1 행과 그 아래 목록
- `docs/spec-harness/implementations/member-f03-v5/verification.md` — 아래 검증 대상의 확인 방법
- `docs/spec-harness/implementations/member-f03-v5/upstream/contract.md` — 공통 오류 코드
- `docs/conventions/exception.md`, `docs/conventions/logging.md`, `docs/conventions/testing.md`
- `docs/spec-harness/implementations/member-f03-v5/plan.md` — "원칙 점검"의 "규칙과 다른 점"(5xx 로그 필드가 `logging.md`와 다른 근거)
- `src/main/java/com/commerce/common/exception/` — `CommonErrorCode`, `GlobalExceptionHandler`
- `src/main/java/com/commerce/common/security/` — `SecurityErrorCode`, `TokenAuthenticationFilter`
- `src/main/java/com/commerce/auth/domain/exception/AuthErrorCode.java`

## 검증 대상

- P-SCN-001 결제·주문·장바구니·관리자 상품 API도 공통 코드 이름으로 답하고, 서버 오류의 원인은 로그의 enum 상수 이름으로 갈린다 (P-FR-001)
- F03-SCN-018 서명이 틀린 토큰, 고친 토큰, refresh token을 `Authorization`에 실은 요청이 `UNAUTHORIZED`이고 컨트롤러에 닿지 않는다 (F03-FR-009)
- F03-SCN-032 관리자 기능을 토큰 없이 부르면 `UNAUTHORIZED`, 일반 회원은 `FORBIDDEN`, 운영자는 컨트롤러에 닿는다 (F03-FR-012)
- 기존 동작 유지: 위 코드 문자열 말고는 모든 API의 상태 코드·흐름이 그대로다

## 구현 지시

1. 위 시나리오를 테스트로 옮기는 것부터 한다. 시나리오에 적힌 값을 그대로 쓴다. P-SCN-001은 `verification.md`대로 예외 처리기의 로그를 잡아 같은 `INTERNAL_ERROR` 응답의 원인이 enum 상수 이름으로 갈리는지 본다.
2. `architecture.md` "오류 코드" 표에서 phase 칸이 1인 행만 바꾼다. 상수는 그대로 두고 `getCode()`가 돌려주는 문자열을 바꾼다. 쓰이지 않게 되는 `AuthErrorCode.UNAUTHORIZED`·`FORBIDDEN`은 지운다.
3. `TokenAuthenticationFilter`는 토큰 검증 실패를 원인과 관계없이 `SecurityErrorCode.UNAUTHORIZED`로 답한다. 검증 실패가 아닌 예외를 401로 바꾸지 않는 지금 동작은 그대로 둔다.
4. `GlobalExceptionHandler`가 5xx를 남기는 로그는 응답 코드 대신 enum 상수 이름을 남긴다. 안전망 처리기도 같다.
5. 옛 코드 문자열을 기대하던 테스트는 기대값 문자열만 새 이름으로 바꾼다. 주문·결제·상품·재고 테스트도 그 줄만 바꾼다.
6. 구현 중 이 문서와 설계 문서에 없는 예외를 만나면 `docs/conventions/exception.md` "공통 처리를 먼저 고른다"를 따른다. 공통 처리로 두었으면 `docs/spec-harness/implementations/member-f03-v5/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: phase 2 행(`AUTH-401-1`~`-5`, `AUTH-503-1`, `MEMBER-409`)과 `MEMBER-404`·`COMMON-409-1`을 바꾸지 마라. 이유: phase 2가 회원 흐름과 함께 바꾸고, 나머지는 계약이 이름을 정하지 않았다.
- 하지 마라: 주문·결제·상품·재고·장바구니·환불의 운영 코드와, 테스트의 코드 기대값 밖의 줄을 고치지 마라. 이유: 이 작업의 범위 밖이다.
- 하지 마라: 상태 코드나 예외 처리 흐름을 바꾸지 마라. 이유: 이 phase는 이름만 바꾼다고 검증한다.
- 하지 마라: 루트 문서(`docs/api-spec.md`·`docs/conventions/` 등)와 `upstream/`을 고치지 마라. 이유: 루트 문서는 Root Sync에서 한 번에 고치고, `upstream/`은 읽기만 한다.
- 하지 마라: `docs/conventions/exception.md` "공통 처리를 먼저 고른다"가 멈추고 물으라고 한 예외(돈이 오가는 흐름, `docs/conventions/spec-constitution.md`의 위험영역 넷, 기능 spec·계약과 부딪힘, 돈·데이터·권한에 피해가 남음)를 공통 처리로 두지 마라. 이유: 사용자 확인이 필요하다. `blocked`로 끝낸다.
- 하지 마라: 코드·테스트 이름·주석에 `FR-###`·`SCN-###` 같은 식별자를 남기지 마라. 이유: spec이 `_archive`로 옮겨지면 뜻을 잃는다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
# expect: 1
grep -rnE '"(COMMON-400|COMMON-500|AUTH-401"|AUTH-403|AUTH-500-1)' src
```
