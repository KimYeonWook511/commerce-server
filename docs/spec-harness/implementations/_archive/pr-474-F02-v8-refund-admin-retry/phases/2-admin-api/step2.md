# Step 2 — retry-refund

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

운영자가 운영자 환불 대상 하나를 골라 운영자 환불을 요청하는 `POST /admin/refunds/{refundId}/retry`를 만든다. 서버는 집고, 토스를 먼저 조회하고, 필요할 때만 마지막 답에 맞는 키로 한 번 보낸다.

## 관련 문서

> 구현 전에 **읽을** 문서. 확인할 대상은 아래 `## 검증 대상`에 적는다.

- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/spec.md` — 이번 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/verification.md` — 시나리오마다 확인하는 방법
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/scenarios.md`·`docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/contract.md` — 가져온 시나리오와 계약(읽기만)
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/openapi.yaml` — `POST /admin/refunds/{refundId}/retry`의 요청·응답 모양과 오류
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/architecture.md` — '운영자 환불의 흐름', '토스 호출'
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/data-model.md` — '마지막 답의 뜻', '운영자 환불이 받은 답', '운영자 환불의 전이', '이 환불의 결제사 취소와 서버가 보내지 않은 취소'
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/adr.md` — ADR-L1, ADR-L3, ADR-L4, ADR-L5, ADR-L8, ADR-L10
- `SendRefundUseCase`·`ReconcileRefundUseCase` — 집기·호출 기록·반영의 기존 모양

## 검증 대상

- F02-SCN-038 토스에서 이 환불의 취소가 성립했지만 응답이 끊긴 채 넘어간 환불을 운영자 환불하면 `SUCCEEDED`이고 토스 취소 호출이 없다 (F02-FR-007, F02-FR-008, F02-FR-016)
- F02-SCN-039 토스가 회복된 뒤 운영자 환불을 되풀이하면 결국 `SUCCEEDED`이고 취소 내역은 하나이며 목록에서 빠진다. 오류 답 뒤 90초 안의 운영자 환불과 오류 답을 잃은 환불의 첫 운영자 환불은 `PENDING`이고 새 취소가 없다. 받아들이지 않음 결제 시도의 환불로도 본다 (F02-FR-008, F02-FR-010, F02-FR-015, F02-FR-016, F02-SC-008)
- F02-SCN-040 운영자 환불에 토스가 답하지 않거나 거절하면 `PENDING`과 그 이유를 받고, 다음 운영자 환불 전까지 배치가 토스를 부르지 않는다 (F02-FR-016)
- F02-SCN-042 진행 중 환불은 `REFUND_NOT_RETRYABLE`, 없는 환불은 `REFUND_NOT_FOUND`, 잘못된 환불 번호는 `INVALID_REQUEST`이고 환불과 토스 취소 내역이 그대로다 (F02-FR-016)
- F02-SCN-044 중 운영자 환불: 로그인하지 않으면 `UNAUTHORIZED`, 운영자가 아니면 `FORBIDDEN`이고 없는 환불·잘못된 환불 번호로 보내도 같은 응답이며 토스 취소 호출이 없다 (F02-FR-017, F02-SC-009)
- F02-SCN-018 중 토스가 회복돼도 운영자 환불 전에는 토스 취소 호출이 없다 (F02-FR-008)
- F02-SCN-020 먼저 전액 취소된 결제의 환불을 운영자 환불해도 `PENDING`이고 토스 취소 호출이 없다 (F02-FR-007, F02-FR-008, F02-FR-016)
- F02-SCN-047 집은 뒤 토스를 부르기 전에 끊긴 상태와 보내기 직전 확인 뒤 답 반영 전에 끊긴 상태에서, 1분 안의 운영자 환불은 토스를 부르지 않고 `PENDING`, 1분 뒤에는 완료가 되고 토스 취소는 많아야 하나다 (F02-FR-011, F02-FR-016)
- F02-SCN-048 일부가 직접 취소된 결제의 환불을 운영자 환불하면 `PENDING`·`NOT_COMPLETED`이고 토스 취소 호출이 없다 (F02-FR-011, F02-FR-015, F02-FR-016)
- P-SCN-003 운영자 환불이 완료되지 않으면 이유와 환불 거절 사유가 그 시도의 결과로 바뀌고, 조회에서 답을 못 받으면 마지막 답의 뜻이 그대로 남는다. 완료되면 null로 보인다 (P-FR-002)
- P-SCN-004 중 마이그레이션으로 채워진 행을 운영자 환불하면 새 키로 보낸다 (P-FR-004)
- P-SCN-005 운영자 환불의 토스 멱등 키가 마지막으로 보낸 요청의 결과와 90초 유예를 따르고, 받은 답마다 까닭·환불 거절 사유·마지막 답의 뜻이 '운영자 환불이 받은 답' 표대로다 (P-FR-004)
- P-SCN-006 조회 실패, 끝나지 않은 표시 취소, 금액이 다른 표시 취소면 보내지 않고 `PENDING`·`NOT_COMPLETED`다 (P-FR-004)
- P-SCN-010 운영자 환불로 완료되면 다음 주문 상세 조회에서 환불 상태와 돌아간 금액이 바뀌어 있다 (P-FR-007)
- P-SCN-011 운영자 환불은 계약의 오류 코드로만 답하고 상태를 `PENDING`·`SUCCEEDED`, 이유를 `NOT_COMPLETED`·`PG_REJECTED`로만 보인다 (F02-FR-016)
- P-SCN-012 승인 서킷이 열려 있어도 운영자 환불은 토스를 부른다 (P-FR-005)
- P-SCN-014 운영자 환불이 조회한 뒤 보내기 전에 그 결제에 취소가 생기면 토스가 거절한다. 그러면 이 환불의 취소는 없고 `PENDING`·`NOT_COMPLETED`다. 끼어든 취소가 서버가 보내지 않은 취소면 다음 운영자 환불은 보내지 않는다. 끼어든 취소가 같은 결제의 다른 환불을 위해 서버가 보낸 취소면 90초 뒤 새 키와 새 잔액으로 보내 완료된다. 운영자 환불의 취소 요청에는 조회한 잔액이 실린다 (P-FR-004, F02-FR-016)

## 구현 지시

1. 검증 대상의 시나리오를 먼저 테스트로 옮긴다. 시나리오와 `docs/spec-harness/implementations/F02-v8-refund-admin-retry/verification.md`가 적은 값·경계·확인 방법을 그대로 쓰고, 기존 테스트 구조에 맞춰 둔다.
2. `PaymentErrorCode`에 `REFUND_NOT_FOUND`(404)·`REFUND_NOT_RETRYABLE`(409)를 계약 이름으로 더한다.
3. `Refund`에 운영자 환불 전이(`claimRetry`·`prepareRetrySend`·`settleRetryWithoutSend`·`settleRetryAnswer`·`releaseRetry`)와 `RetryClaim`을 더하고, `Payment.confirmRefundByPg`가 운영자 환불 시작 시각이 있는 `MANUAL_REVIEW`를 완료할 수 있게 한다. 받는 조건·바꾸는 것·돌려주는 것은 `docs/spec-harness/implementations/F02-v8-refund-admin-retry/data-model.md` '운영자 환불의 전이'가 정본이고, 1분·90초는 `RefundPostProcessPolicy`에 둔다.
4. `RefundRecheckPolicy`에 조회 결과와 취소 답으로 운영자 환불의 다음 행동을 정하는 판정을 더한다. 갈래는 `docs/spec-harness/implementations/F02-v8-refund-admin-retry/architecture.md` '운영자 환불의 흐름' 3과 `docs/spec-harness/implementations/F02-v8-refund-admin-retry/data-model.md` '운영자 환불이 받은 답' 표를 따른다.
5. `RefundService`에 운영자 환불 전이 트랜잭션을 더한다. 근거가 낡았으면 바꾸지 않는다.
6. `PgCallSource`에 `ADMIN_REQUEST`를 더한다. 회원 요청과 같은 제한 시간을 쓰고 승인 서킷을 거치지 않는다.
7. `RetryRefundUseCase`가 `docs/spec-harness/implementations/F02-v8-refund-admin-retry/architecture.md` '운영자 환불의 흐름' 1~8을 트랜잭션 없이 한다. 호출 기록·인증 실패 알림은 자동 흐름과 같은 모양으로 한다. 경합에 진 경우의 다시 하기는 다음 step이 더하므로, 이 step은 경합 없이 한 요청씩 들어오는 경우를 완성한다. 토스 취소 요청의 잔액 확인 값에는 그 요청의 조회가 읽은 잔액을 싣는다.
8. `AdminRefundController`에 `POST /admin/refunds/{refundId}/retry`를 더한다. 응답 모양은 `docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/openapi.yaml`을 따른다.
9. 처리 중 멈춤(F02-SCN-047)은 DB에 운영자 환불 시작 시각을 남긴 행을 만들고 시계를 옮겨 본다.
10. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 이 작업은 환불, 곧 돈이 오가는 흐름이라 설계(`docs/spec-harness/implementations/F02-v8-refund-admin-retry/architecture.md`, `docs/spec-harness/implementations/F02-v8-refund-admin-retry/data-model.md`)에 없는 예외를 찾으면 공통 처리로 두지 말고 `status: blocked`로 끝내 상황을 보고한다. `docs/spec-harness/implementations/F02-v8-refund-admin-retry/spec.md` Clarifications의 '운영자 환불 중 계약에 없는 예외'는 실행 중 예상하지 못한 오류를 따로 잡지 않고 `GlobalExceptionHandler`에 맡긴다는 뜻이고, 구현 중 찾은 예외를 묻지 않고 공통 처리로 둬도 된다는 허락이 아니다. blocked로 보고한 뒤 사용자가 공통 처리로 두라고 한 예외는 `docs/spec-harness/implementations/F02-v8-refund-admin-retry/common-handling-checks.md`에 `- [ ]` 한 줄로 적는다.

## 주의사항

- 하지 마라: 토스 호출을 트랜잭션 안에서 하는 것. 이유: `docs/spec-harness/implementations/F02-v8-refund-admin-retry/plan.md` '원칙 점검'의 트랜잭션 경계.
- 하지 마라: `@Transactional` 메서드 안에서 낙관 락 충돌을 잡아 다시 시도하는 것. 이유: 첫 충돌로 트랜잭션이 롤백만 할 수 있는 상태가 돼 다시 시도가 모두 실패한다(`docs/conventions/optimistic-lock.md`).
- 하지 마라: `payment/domain`에 로그를 남기는 것. 이유: `docs/conventions/logging.md`가 도메인 로그를 막는다.
- 하지 마라: `docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드·테스트 이름·주석에 `F02-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: spec은 작업 뒤 `_archive`로 옮겨져 ID가 뜻을 잃는다(`CLAUDE.md` 핵심 규칙 4). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 실제 토스 API나 실제 Slack webhook을 부르는 것, `.env*`의 값을 읽어 로그·출력에 내는 것. 이유: 실제 결제사·Slack 호출은 사용자에게 먼저 물어야 하고, 비밀 값은 화면·로그에 내지 않는다.
- 하지 마라: spec 문서와 지금 코드가 어긋날 때 한쪽을 골라 메우는 것. 이유: 결제·환불은 위험영역이라 가정으로 메우지 않는다. `status: blocked`로 끝내고 어긋난 곳을 보고한다.
- 하지 마라: 운영자 환불이 처리 중일 때 상태를 `MANUAL_REVIEW` 밖으로 바꾸는 것. 이유: 계약은 운영자 환불을 처리하는 동안에도 운영자 환불 대상이라고 정한다.
- 하지 마라: 조회에서 이 환불의 취소가 없다는 것을 확인하지 못했는데 토스에 취소를 보내는 것. 이유: 토스에서 같은 환불이 두 번 취소될 수 있다.
- 하지 마라: 운영자 환불이 완료되지 않은 것을 4xx·5xx로 답하는 것. 이유: 계약은 완료되지 않은 운영자 환불을 200의 `PENDING`으로 답한다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew batchTest
./gradlew concurrencyTest
```
