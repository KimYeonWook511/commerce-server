# Step 1 — toss-cancel-adapter

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

결제사 port에 취소와 환불 취소 조회를 더하고, 토스 어댑터가 취소 답을 도메인의 뜻으로 가르고 취소 내역에서 이 환불의 결제사 취소를 가른다.

## 관련 문서

- `docs/spec-harness/implementations/F02-v6-payment-refund/spec.md` — 이번 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/F02-v6-payment-refund/verification.md` — 시나리오마다 확인하는 방법
- `docs/spec-harness/implementations/F02-v6-payment-refund/upstream/scenarios.md`·`docs/spec-harness/implementations/F02-v6-payment-refund/upstream/contract.md` — 가져온 시나리오와 계약(읽기만)
- `docs/spec-harness/implementations/F02-v6-payment-refund/architecture.md` — '결제사 port'
- `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md` — 'Aggregate'의 `PgRefundCancel`, '`pendingAnswer` 값', '`reviewCode` 값', '취소 답' 표, '이 환불의 결제사 취소'
- `docs/spec-harness/implementations/F02-v6-payment-refund/toss-error-codes.md` — 토스 '전체 에러 목록' 사본(143개)
- `docs/spec-harness/implementations/F02-v6-payment-refund/adr.md` — ADR-L1·L2·L12·L13
- `docs/payment-gateway/toss-sandbox.md` 5차 — 취소 응답과 `cancels[]` 모양(참고)
- `ApprovePaymentUseCase`·`PgCallLogService` — 승인의 호출 기록 모양

## 검증 대상

- P-SCN-002 토스 취소 답이 '취소 답' 표의 줄마다 그 갈래와 보류한 답 값으로 갈린다. 어댑터 테스트가 '전체 에러 목록'의 모든 코드를 넣어 `NO_ANSWER`로 가는 것이 없는지 본다 (P-FR-004). sandbox 확인은 step 2
- P-SCN-004 취소 내역에서 '이 환불의 결제사 취소'를 모두 만족하는 항목만 이 환불의 것으로 본다 (P-FR-003)
- P-SCN-001 중 요청 모양: `Idempotency-Key`가 `<환불 키>-<시도 번호>`, `cancelReason`이 `[<토스 멱등 키>] <환불 사유>`, `cancelAmount`가 환불 금액이고 `refundableAmount`가 없다 (P-FR-003, P-FR-005). sandbox 확인은 step 2

## 구현 지시

1. 검증 대상의 시나리오를 먼저 테스트로 옮긴다. 시나리오와 `docs/spec-harness/implementations/F02-v6-payment-refund/verification.md`가 적은 값·경계·확인 방법을 그대로 쓰고, 기존 테스트 구조에 맞춰 둔다.
2. `PaymentGatewayPort`에 `cancel`과 `findRefundCancel`을 `docs/spec-harness/implementations/F02-v6-payment-refund/architecture.md` '결제사 port'의 시그니처로 더한다. 답의 뜻 `PgCancelAnswer`, 조회 결과 `PgRefundLookup`, 결제사 취소 항목 `PgRefundCancel`(어댑터가 읽은 환불 키·취소 상태·취소 금액·`transactionKey`·`canceledAt`)은 `payment/domain` 타입이다.
3. 보류한 답 enum(`pendingAnswer` 값)과 새 `RefundReviewCode` 값을 `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md`대로 이 step에서 더한다. 옛 값을 지우는 일과 `Refund` 매핑은 phase 3 step 1이 한다.
4. `TossCancelClassifier`가 `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md` '취소 답' 표대로 가른다. 위에서부터 처음 맞는 줄이 이긴다. "토스 문서에 있는 코드"는 `toss-error-codes.md`의 143개다. 어댑터가 이 목록을 상수로 둔다. `toss-error-codes.md`는 손으로 옮기지 말고 그대로 복사해 테스트 자원으로 둔다. 테스트가 그 자원의 코드 143개와 어댑터 상수가 같은지 본다. 목록에 없는 코드는 `NO_ANSWER`, 목록에 있고 앞 줄에 걸리지 않는 코드는 `REJECTED`다. 코드 없는 5xx·429와 읽기 시간 초과는 `NO_ANSWER`다.
5. 취소 응답과 조회의 `cancels[]`에서 `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md` '이 환불의 결제사 취소'의 조건을 모두 만족하는 항목만 골라 `PgRefundCancel`로 넘긴다. `cancelReason` 만들기와 읽기는 어댑터 안에서 끝낸다.
6. 인증 실패(401 `UNAUTHORIZED_KEY`, 400 `INVALID_API_KEY`)와 서킷이 실패로 셀 답(연결 실패, 읽기 시간 초과, 429, 5xx)을 결과에 함께 싣는다. 취소·조회 결과에 토스 코드를 승인의 `reason`처럼 결제사 이름이 없는 기록·알림용 문자열로 싣는다. 이 문자열은 `reviewDetail`, 인증 실패 알림, 에러 로그에 쓰고 분기에는 쓰지 않는다.
7. `PgCancelResult`에 승인의 `callRecord()`처럼 호출 기록 값을 싣는다. 허용 필드에 `cancels[]`의 `transactionKey`·`cancelAmount`·`cancelStatus`·`canceledAt`·`cancelReason`을 더한다. 기록 행을 만들고 채우는 일은 phase 3 step 2의 `SendRefundUseCase`가 한다. 조회는 기록하지 않는다.
8. 읽기 제한 시간은 회원 요청 10초, 환불 배치의 취소·조회 65초, 연결 3초다. 결제 대사의 5초는 그대로다.
9. 테스트용 결제사(`FakePaymentGateway`)가 thread-safe하게 동작하며, 같은 토스 멱등 키에 첫 답을 돌려주고 결제마다 취소 내역을 쌓아 조회에 돌려주게 한다. 같은 키 요청이 처리 중이면 `IDEMPOTENT_REQUEST_PROCESSING`, 같은 결제의 다른 키 취소가 처리 중이면 `ALREADY_REFUNDING_PAYMENT`로 답한다. 테스트가 특정 호출을 붙잡아 두었다가 풀 수 있는 장치(latch 등)를 둔다. 이 두 동시 요청 동작은 토스 문서로 확인하지 않은 가정이라고 클래스 주석에 한 줄 적는다.
10. `FakePaymentGateway`를 쓰는 기존 batch·concurrency 테스트도 통과해야 한다.
11. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 이 작업은 "적지 않은 예외는 공통 처리를 따른다"를 승인받지 않았으므로, 설계(`docs/spec-harness/implementations/F02-v6-payment-refund/architecture.md` '오류 코드', `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md`)에 없는 예외는 공통 처리로 두지 말고 `status: blocked`로 끝내 상황을 보고한다. 공통 처리로 둔 것이 생기면 `docs/spec-harness/implementations/F02-v6-payment-refund/common-handling-checks.md`에 `- [ ]` 한 줄로 적는다.

## 주의사항

- 하지 마라: 어댑터 밖에서 토스 코드로 분기하는 것, `cancelReason` 형식·토스 DTO를 `infrastructure/pg/toss/` 밖으로 내보내는 것. 이유: `applicationAndPresentationDoNotDependOnPgBoundary` 규칙과 ADR-L1이 막는다.
- 하지 마라: 토스 어댑터에서 `PgCallLogService`를 부르는 것. 이유: infrastructure가 application 서비스에 기대게 된다(`docs/conventions/package-structure.md` 의존 방향).
- 하지 마라: 토스 응답 원본을 로그나 호출 기록에 남기는 것. 이유: 허용하지 않은 필드(카드 정보 등)가 남는다.
- 하지 마라: `docs/spec-harness/implementations/F02-v6-payment-refund/upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드·테스트 이름·주석에 `F02-SCN-…`·`P-SCN-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: spec은 작업 뒤 `_archive`로 옮겨져 ID가 뜻을 잃는다(`CLAUDE.md` 핵심 규칙 4). 근거가 필요하면 문장으로 적는다.
- 하지 마라: `GlobalExceptionHandler`·`CommonErrorCode`와 회원(member) 도메인을 고치는 것. 이유: 설계가 바꾸지 않기로 했고 이번 범위 밖이다.
- 하지 마라: spec 문서와 지금 코드가 어긋날 때 한쪽을 골라 메우는 것. 이유: 결제·환불은 위험영역이라 가정으로 메우지 않는다. `status: blocked`로 끝내고 어긋난 곳을 보고한다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew batchTest
./gradlew concurrencyTest
```
