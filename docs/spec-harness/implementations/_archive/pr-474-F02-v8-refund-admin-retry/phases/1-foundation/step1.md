# Step 1 — refund-review-reason-and-migration

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

환불에 환불 거절 사유와 운영자 환불 시작 시각 컬럼을 더하고(V20), 운영자 환불 대상인 이유를 까닭에서 정하며, 넘길 때 마지막 답의 뜻을 지우지 않게 한다. 자동 흐름이 넘길 때 토스 `message`가 환불 거절 사유로 남는다.

## 관련 문서

> 구현 전에 **읽을** 문서. 확인할 대상은 아래 `## 검증 대상`에 적는다.

- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/spec.md` — 이번 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/verification.md` — 시나리오마다 확인하는 방법
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/scenarios.md`·`docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/contract.md` — 가져온 시나리오와 계약(읽기만)
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/data-model.md` — '용어', '상태', '까닭과 운영자 환불 대상인 이유', '마지막 답의 뜻'
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/db-schema.md` — V20 마이그레이션과 이미 있는 행
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/architecture.md` — '토스 호출'의 `PgCancelResult`·자동 흐름 줄, '지우는 것'의 `Refund.toManualReview` 줄
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/adr.md` — ADR-L4, ADR-L6
- `docs/conventions/persistence.md` — 마이그레이션과 enum 매핑

## 검증 대상

- P-SCN-002 넘기는 경로마다 이유가 정해지고, 취소될 수 없다는 네 코드만 `PG_REJECTED`와 토스 `message`이며 나머지는 `NOT_COMPLETED`이고 환불 거절 사유가 비어 있다. `message` 없는 거절은 환불 거절 사유가 비어 있다 (P-FR-002)
- P-SCN-003 중 완료가 된 환불은 이유와 환불 거절 사유가 null로 보인다 (P-FR-002)
- P-SCN-004 마이그레이션이 지금 스키마 위에서 적용되고, 이미 `MANUAL_REVIEW`인 행의 이유가 까닭에서 정해지고 환불 거절 사유는 비어 있으며, 토스 문서에 있는 오류 코드에서 온 행은 마지막 답의 뜻이 `REJECTED`·`CLAIMED_CANCELED`로 채워진다 (P-FR-003, P-FR-004). 목록에 나오고 운영자 환불할 수 있는지는 phase 2가 본다
- P-SCN-005 중 넘길 때 마지막 답의 뜻이 지워지지 않는다 (P-FR-004)
- 기존 환불 흐름(접수·발송·대사·1시간 넘기기)의 동작 유지. F02-SCN-016·017·025·027·032·033은 기존 API 통합 테스트가 그대로 확인한다 (F02-FR-007, F02-FR-008, F02-FR-009, F02-FR-011)

## 구현 지시

1. 검증 대상의 시나리오를 먼저 테스트로 옮긴다. 시나리오와 `docs/spec-harness/implementations/F02-v8-refund-admin-retry/verification.md`가 적은 값·경계·확인 방법을 그대로 쓰고, 기존 테스트 구조에 맞춰 둔다.
2. `docs/spec-harness/implementations/F02-v8-refund-admin-retry/db-schema.md`의 V20을 Flyway 마이그레이션으로 더한다. `AFTER` 위치는 지금 DDL을 보고 맞춘다. 마이그레이션이 이미 있는 행을 채우는 것은 마이그레이션 테스트로 본다.
3. `Refund`에 환불 거절 사유와 운영자 환불 시작 시각을 더한다. 운영자 환불 시작 시각은 마이크로초까지 저장한다. `RefundBasis`에 운영자 환불 시작 시각을 더한다.
4. `RefundReviewReason`(`NOT_COMPLETED`·`PG_REJECTED`)을 더하고 까닭(`RefundReviewCode`)에서 이유를 정한다. 운영자 환불이 쓸 새 까닭 다섯도 이 표에 함께 더한다. 표는 `docs/spec-harness/implementations/F02-v8-refund-admin-retry/data-model.md` '까닭과 운영자 환불 대상인 이유'가 정본이다.
5. 운영자 환불 대상으로 가거나 머무는 전이는 모두 관문 하나(`toManualReview(까닭, 상세, 토스 message)`)를 거친다. 환불 거절 사유는 이유가 `PG_REJECTED`이고 `message`가 있을 때만 255자에서 잘라 남긴다. `toManualReview`가 마지막 답의 뜻을 지우는 줄을 없애고, 마지막 답의 뜻은 `docs/spec-harness/implementations/F02-v8-refund-admin-retry/data-model.md` '마지막 답의 뜻' 표대로 남긴다.
6. `Refund.reviewReason()`·`rejectReason()`은 `MANUAL_REVIEW`가 아니면 null을 돌려준다.
7. `PgCancelResult`에 토스 오류 응답의 `message`를 더하고, 자동 흐름(`SendRefundUseCase`의 답 반영)이 그것을 관문까지 넘긴다.
8. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 이 작업은 환불, 곧 돈이 오가는 흐름이라 설계(`docs/spec-harness/implementations/F02-v8-refund-admin-retry/architecture.md`, `docs/spec-harness/implementations/F02-v8-refund-admin-retry/data-model.md`)에 없는 예외를 찾으면 공통 처리로 두지 말고 `status: blocked`로 끝내 상황을 보고한다. `docs/spec-harness/implementations/F02-v8-refund-admin-retry/spec.md` Clarifications의 '운영자 환불 중 계약에 없는 예외'는 실행 중 예상하지 못한 오류를 따로 잡지 않고 `GlobalExceptionHandler`에 맡긴다는 뜻이고, 구현 중 찾은 예외를 묻지 않고 공통 처리로 둬도 된다는 허락이 아니다. blocked로 보고한 뒤 사용자가 공통 처리로 두라고 한 예외는 `docs/spec-harness/implementations/F02-v8-refund-admin-retry/common-handling-checks.md`에 `- [ ]` 한 줄로 적는다.

## 주의사항

- 하지 마라: 토스 호출을 트랜잭션 안에서 하는 것. 이유: `docs/spec-harness/implementations/F02-v8-refund-admin-retry/plan.md` '원칙 점검'의 트랜잭션 경계.
- 하지 마라: `@Transactional` 메서드 안에서 낙관 락 충돌을 잡아 다시 시도하는 것. 이유: 첫 충돌로 트랜잭션이 롤백만 할 수 있는 상태가 돼 다시 시도가 모두 실패한다(`docs/conventions/optimistic-lock.md`).
- 하지 마라: `payment/domain`에 로그를 남기는 것. 이유: `docs/conventions/logging.md`가 도메인 로그를 막는다.
- 하지 마라: `docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드·테스트 이름·주석에 `F02-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: spec은 작업 뒤 `_archive`로 옮겨져 ID가 뜻을 잃는다(`CLAUDE.md` 핵심 규칙 4). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 실제 토스 API나 실제 Slack webhook을 부르는 것, `.env*`의 값을 읽어 로그·출력에 내는 것. 이유: 실제 결제사·Slack 호출은 사용자에게 먼저 물어야 하고, 비밀 값은 화면·로그에 내지 않는다.
- 하지 마라: spec 문서와 지금 코드가 어긋날 때 한쪽을 골라 메우는 것. 이유: 결제·환불은 위험영역이라 가정으로 메우지 않는다. `status: blocked`로 끝내고 어긋난 곳을 보고한다.
- 하지 마라: 운영자 환불 대상인 이유를 컬럼으로 두는 것. 이유: `docs/spec-harness/implementations/F02-v8-refund-admin-retry/adr.md` ADR-L6이 까닭에서 정하기로 했다.
- 하지 마라: 이미 머지된 마이그레이션 파일을 고치는 것. 이유: `docs/conventions/persistence.md`.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew batchTest
./gradlew concurrencyTest
```
