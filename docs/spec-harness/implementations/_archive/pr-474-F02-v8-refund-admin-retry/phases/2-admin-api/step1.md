# Step 1 — review-refund-list

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

운영자가 운영자 환불 대상을 환불이 열린 순서로 20개씩 보는 `GET /admin/refunds`를 만든다.

## 관련 문서

> 구현 전에 **읽을** 문서. 확인할 대상은 아래 `## 검증 대상`에 적는다.

- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/spec.md` — 이번 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/verification.md` — 시나리오마다 확인하는 방법
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/scenarios.md`·`docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/contract.md` — 가져온 시나리오와 계약(읽기만)
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/openapi.yaml` — `GET /admin/refunds`의 요청·응답 모양
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/architecture.md` — '더하는 것'의 `AdminRefundController`·`GetReviewRefundsUseCase`·`ReviewRefundRow`
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/db-schema.md` — 목록 인덱스
- `AdminStockController`·`AdminProductController` — 관리자 API와 페이지 응답의 기존 모양

## 검증 대상

- F02-SCN-043 운영자 환불 대상만 열린 순서로 20개씩 보이고, 진행 중·완료 환불은 없으며, 구매자 이름·이메일이 없다. 페이지 번호 0·음수·숫자가 아님은 `INVALID_REQUEST`, 페이지 번호가 없으면 1쪽, 환불이 없는 쪽은 빈 목록이다 (F02-FR-015, F02-SC-005)
- F02-SCN-044 중 목록: 로그인하지 않으면 `UNAUTHORIZED`, 운영자가 아니면 `FORBIDDEN`이고 잘못된 페이지 번호로 보내도 같은 응답이다 (F02-FR-017, F02-SC-009)
- F02-SCN-018 중 1시간이 지나 넘어간 환불이 목록에 `NOT_COMPLETED`로 보인다. 받아들이지 않음 결제 시도의 환불로도 본다 (F02-FR-008, F02-FR-010, F02-FR-015)
- F02-SCN-019 중 거절로 넘어간 환불이 목록에 `PG_REJECTED`와 토스 `message`로 보인다 (F02-FR-008, F02-FR-015)
- F02-SCN-020 중 먼저 전액 취소된 결제의 환불이 목록에 보인다 (F02-FR-008)
- P-SCN-004 중 마이그레이션으로 채워진 이미 넘어간 행이 목록에 나온다 (P-FR-003)
- P-SCN-011 중 목록은 계약의 오류 코드로만 답하고 이유를 `NOT_COMPLETED`·`PG_REJECTED`로만 보인다 (F02-FR-015)

## 구현 지시

1. 검증 대상의 시나리오를 먼저 테스트로 옮긴다. 시나리오와 `docs/spec-harness/implementations/F02-v8-refund-admin-retry/verification.md`가 적은 값·경계·확인 방법을 그대로 쓰고, 기존 테스트 구조에 맞춰 둔다.
2. `AdminRefundController`를 `@RequireRole(Role.ROLE_ADMIN)`으로 만들고 `GET /admin/refunds`를 둔다. 페이지 번호 규칙과 페이지 응답은 기존 관리자 목록과 같은 방식으로 한다.
3. `GetReviewRefundsUseCase`가 `MANUAL_REVIEW` 환불을 `(created_at, id)` 순서로 한 쪽(20개)과 전체 수를 읽는다. 목록 한 줄(`ReviewRefundRow`)은 `docs/spec-harness/implementations/F02-v8-refund-admin-retry/architecture.md` '더하는 것'대로 읽고, 이유는 까닭에서 정한다.
4. 응답 필드 이름과 모양은 `docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/openapi.yaml`을 따른다.
5. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 이 step은 돈이 오가지 않으므로, 설계(`docs/spec-harness/implementations/F02-v8-refund-admin-retry/architecture.md`, `docs/spec-harness/implementations/F02-v8-refund-admin-retry/data-model.md`)에 없는 예외가 위험영역에 닿지 않고 기능 spec·계약과 부딪히지 않으며 돈·데이터·권한에 피해를 남기지 않으면 공통 처리로 두고 `docs/spec-harness/implementations/F02-v8-refund-admin-retry/common-handling-checks.md`에 `- [ ]` 한 줄로 상황과 피해가 없다고 본 이유를 적는다. 그 밖의 예외는 `status: blocked`로 끝내 상황을 보고한다.

## 주의사항

- 하지 마라: 토스 호출을 트랜잭션 안에서 하는 것. 이유: `docs/spec-harness/implementations/F02-v8-refund-admin-retry/plan.md` '원칙 점검'의 트랜잭션 경계.
- 하지 마라: `@Transactional` 메서드 안에서 낙관 락 충돌을 잡아 다시 시도하는 것. 이유: 첫 충돌로 트랜잭션이 롤백만 할 수 있는 상태가 돼 다시 시도가 모두 실패한다(`docs/conventions/optimistic-lock.md`).
- 하지 마라: `payment/domain`에 로그를 남기는 것. 이유: `docs/conventions/logging.md`가 도메인 로그를 막는다.
- 하지 마라: `docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드·테스트 이름·주석에 `F02-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: spec은 작업 뒤 `_archive`로 옮겨져 ID가 뜻을 잃는다(`CLAUDE.md` 핵심 규칙 4). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 실제 토스 API나 실제 Slack webhook을 부르는 것, `.env*`의 값을 읽어 로그·출력에 내는 것. 이유: 실제 결제사·Slack 호출은 사용자에게 먼저 물어야 하고, 비밀 값은 화면·로그에 내지 않는다.
- 하지 마라: spec 문서와 지금 코드가 어긋날 때 한쪽을 골라 메우는 것. 이유: 결제·환불은 위험영역이라 가정으로 메우지 않는다. `status: blocked`로 끝내고 어긋난 곳을 보고한다.
- 하지 마라: 응답에 구매자 이름·이메일·회원 번호·결제 키를 싣는 것. 이유: 계약이 구매자 이름과 이메일을 막고, 나머지는 운영자 환불에 필요 없다.
- 하지 마라: 토큰 필터의 화이트리스트를 바꾸는 것. 이유: `/admin/**`는 로그인이 필요하다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew batchTest
./gradlew concurrencyTest
```
