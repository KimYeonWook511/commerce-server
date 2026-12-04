# Step 1 — common-error-code-names

## 목표

공통 오류 코드 이름(`INVALID_REQUEST`·`UNAUTHORIZED`·`FORBIDDEN`·`INTERNAL_ERROR`)과 5xx 로그의 enum 상수 이름은 지금 코드에 이미 있다. 쓰이지 않는 `AuthErrorCode` 상수를 지우고, 아래 시나리오가 테스트로 확인되는지 맞춘다. 상태 코드와 흐름은 그대로다.

## 관련 문서

- `docs/spec-harness/implementations/member-f03-v5/architecture.md` — "오류 코드"의 머리말과 표 아래 목록
- `docs/spec-harness/implementations/member-f03-v5/verification.md` — 아래 검증 대상의 확인 방법
- `docs/spec-harness/implementations/member-f03-v5/upstream/contract.md` — 공통 오류 코드
- `docs/conventions/exception.md`, `docs/conventions/logging.md`, `docs/conventions/testing.md`
- `src/main/java/com/commerce/common/exception/` — `CommonErrorCode`, `GlobalExceptionHandler`와 그 테스트
- `src/main/java/com/commerce/common/security/` — `SecurityErrorCode`, `TokenAuthenticationFilter`, `AuthorizationInterceptor`와 그 테스트
- `src/main/java/com/commerce/auth/domain/exception/AuthErrorCode.java`

## 검증 대상

- P-SCN-001 결제·주문·장바구니·관리자 상품 API도 공통 코드 이름으로 답하고, 서버 오류의 원인은 로그의 enum 상수 이름으로 갈린다 (P-FR-001)
- F03-SCN-018 서명이 틀린 토큰, 고친 토큰, refresh token을 `Authorization`에 실은 요청이 `UNAUTHORIZED`이고 컨트롤러에 닿지 않는다 (F03-FR-009)
- F03-SCN-032 관리자 기능을 토큰 없이 부르면 `UNAUTHORIZED`, 일반 회원은 `FORBIDDEN`, 운영자는 컨트롤러에 닿는다 (F03-FR-012)
- 기존 동작 유지: 모든 API의 응답 코드·상태 코드·흐름이 그대로다

## 구현 지시

1. 위 시나리오의 입력마다 그 결과를 단언하는 테스트가 있어야 한다. 이미 그대로 단언하는 테스트가 있으면 쓰고, 없으면 더한다. 시나리오에 적힌 값을 그대로 쓴다. 완료 보고의 summary에 시나리오마다 확인한 테스트의 클래스·메서드 이름을 적는다.
   - P-SCN-001: `verification.md`대로 예외 처리기의 로그를 잡아 같은 `INTERNAL_ERROR` 응답의 원인이 enum 상수 이름으로 갈리는지 본다.
   - F03-SCN-018: 세 입력(서명이 틀린 토큰, 고친 토큰, refresh token) 각각이 `UNAUTHORIZED`이고 컨트롤러에 닿지 않는지 본다. refresh token을 access 자리에서 거부하는 것은 검증기의 일이라 `JwtTokenValidatorTest`에서 본다.
   - F03-SCN-032: 토큰 없음·일반 회원·운영자 각각의 결과를 본다.
2. `AuthErrorCode`의 `UNAUTHORIZED`·`FORBIDDEN`·`INTERNAL_ERROR`는 쓰는 곳이 없으니 지운다. 쓰는 곳이 있으면 지우지 말고 `blocked`로 끝낸다.
3. 구현 중 이 문서와 설계 문서에 없는 예외를 만나면 `docs/conventions/exception.md` "공통 처리를 먼저 고른다"를 따른다. 공통 처리로 두었으면 `docs/spec-harness/implementations/member-f03-v5/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다.

## 주의사항

- 하지 마라: phase 2 행(`AUTH-401-1`~`-5`, `AUTH-503-1`, `MEMBER-409`)과 `MEMBER-404`·`COMMON-409-1`을 바꾸지 마라. 이유: phase 2가 회원 흐름과 함께 바꾸고, 나머지는 계약이 이름을 정하지 않았다.
- 하지 마라: 주문·결제·상품·재고·장바구니·환불의 코드와 기존 테스트를 고치지 마라. 이유: 이 작업의 범위 밖이다.
- 하지 마라: 응답 코드·상태 코드·예외 처리 흐름을 바꾸지 마라. 이유: 이 phase는 쓰이지 않는 상수만 지운다.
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
