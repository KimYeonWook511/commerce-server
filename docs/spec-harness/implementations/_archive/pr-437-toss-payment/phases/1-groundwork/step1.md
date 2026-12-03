# Step 1 — common-error-codes

## 목표

모든 API가 함께 쓰는 오류 코드를 계약 이름(`INVALID_REQUEST`·`UNAUTHORIZED`·`FORBIDDEN`·`INTERNAL_ERROR`)으로 바꾸고, 서버 오류의 원인을 로그에서 가른다.

## 관련 문서

- `docs/spec-harness/implementations/toss-payment/spec.md` — 맡는 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/toss-payment/verification.md` — 시나리오별 확인 방법(이 step의 검증 대상 행)
- `docs/spec-harness/implementations/toss-payment/upstream/` — 가져온 기능 spec. 읽기만 한다
- `docs/spec-harness/implementations/toss-payment/api-spec.md` '오류 코드'
- `docs/spec-harness/implementations/toss-payment/architecture.md` '오류 코드'
- `docs/spec-harness/implementations/toss-payment/common-handling-checks.md`
- `docs/conventions/exception.md` — `GlobalExceptionHandler` 안전망, 공통 처리를 먼저 고른다
- `docs/conventions/logging.md`

## 검증 대상

- P-SCN-011 결제 밖의 API도 공통 오류 코드를 계약 이름으로 돌려주고, 서버 오류 원인과 락 대기 실패가 로그에서 갈린다 (P-FR-007)

## 구현 지시

1. 이 step의 `## 검증 대상` 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오와 `verification.md`가 적은 값·경계를 그대로 쓴다. 테스트를 어느 클래스에 어떤 이름으로 둘지는 기존 테스트 구조에 맞춘다.
2. 공통 오류 코드의 응답 `code` 값을 바꾼다: `COMMON-400` → `INVALID_REQUEST`, `AUTH-401` → `UNAUTHORIZED`, `AUTH-403` → `FORBIDDEN`, `COMMON-500`·`COMMON-500-*` 등 서버 오류 → `INTERNAL_ERROR`. `INVALID_REQUEST`의 `data`는 필드별 사유이고 그 밖의 오류 `data`는 `null`이다.
3. 인증 필터·인터셉터·리졸버가 막은 호출은 토큰이 만료·무효·없음(`AUTH-401-2`·`AUTH-401-3`·`AUTH-401-4`)이어도 응답 코드가 `UNAUTHORIZED`다. 로그인·회원 가입·토큰 재발급 API 자체가 내는 `AUTH-401-1`·`AUTH-401-3`·`AUTH-401-5`는 그대로 둔다.
4. 서버 오류 여러 가지가 응답에서는 `INTERNAL_ERROR` 하나로 보이되, 로그에는 원인(예: 락 대기 시간 초과, 유일 제약 위반, 그 밖)이 갈리는 값으로 남게 한다. 락 대기 실패는 다른 500과 반드시 구분된다.
5. 주문·장바구니·회원 등 다른 도메인의 도메인별 코드는 바꾸지 않는다. 결제 도메인 코드는 이후 step이 바꾼다.
6. 바뀐 코드 문자열을 비교하던 기존 테스트를 새 이름으로 고친다.

## 주의사항

- 하지 마라: 설계 문서에 없는 예외를 임의로 처리하지 마라. 돈이 오가는 흐름이나 위험영역에 닿거나, 기능 spec·계약과 부딪히거나, 돈·데이터·권한에 피해가 남으면 `status: blocked`로 끝낸다. 그 밖에는 공통 처리(`GlobalExceptionHandler`)에 맡기고 `docs/spec-harness/implementations/toss-payment/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다. 이유: 기록 없이 공통 처리로 넘어간 예외는 머지 전 확인에 잡히지 않는다(`docs/conventions/exception.md` '공통 처리를 먼저 고른다').
- 하지 마라: `upstream/`과 기능 spec 저장소를 고치지 마라. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드 주석·테스트 이름에 `F01-…`·`P-SCN-…`·`ADR-L…` 같은 식별자를 남기지 마라. 이유: 작업이 끝나면 뜻을 잃는다(`CLAUDE.md` 핵심 규칙). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 루트 문서(`docs/api-spec.md`·`docs/db-schema.md`·`docs/architecture.md`·`docs/adr/`·`docs/conventions/`)를 고치지 마라. 이유: Root Sync 단계에서 한 번에 고친다.
- 하지 마라: 시크릿 키·실제 결제 키·카드 정보를 코드·테스트·설정 파일에 넣지 마라. 이유: 저장소에 남는다. 실행 중 로그의 결제 키 MDC는 `docs/conventions/logging.md`를 따른다. 테스트는 가짜 값을 쓴다.
- 하지 마라: 로그인·토큰 재발급 API 자체가 내는 세부 코드를 바꾸지 마라. 이유: 계약은 공통 코드만 바꾼다(`spec.md` Clarifications 2026-12-01).

## Acceptance Criteria

```bash
./gradlew test
```
