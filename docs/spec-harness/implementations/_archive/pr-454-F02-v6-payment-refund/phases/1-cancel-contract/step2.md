# Step 2 — cancel-contract-judgment

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

취소 API가 계약의 판정 순서와 오류 코드로 답하고, 취소 멱등 키를 회원 단위로 찾으며, 환불 상태를 `PENDING`·`SUCCEEDED`로만 보인다. 환불은 아직 `READY`로 남고 토스를 부르지 않는다.

## 관련 문서

- `docs/spec-harness/implementations/F02-v6-payment-refund/spec.md` — 이번 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/F02-v6-payment-refund/verification.md` — 시나리오마다 확인하는 방법
- `docs/spec-harness/implementations/F02-v6-payment-refund/upstream/scenarios.md`·`docs/spec-harness/implementations/F02-v6-payment-refund/upstream/contract.md` — 가져온 시나리오와 계약(읽기만)
- `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md` — '취소 요청을 받을 때'의 판정 순서 표와 그 아래 문단, '주문 취소 요청 대조'
- `docs/spec-harness/implementations/F02-v6-payment-refund/architecture.md` — '회원 취소 흐름', '오류 코드'
- `docs/spec-harness/implementations/F02-v6-payment-refund/adr.md` — ADR-L4·L7
- `docs/conventions/exception.md`

## 검증 대상

- F02-SCN-003, F02-SCN-005, F02-SCN-008~F02-SCN-013, F02-SCN-015, F02-SCN-021, F02-SCN-023, F02-SCN-027~F02-SCN-029, F02-SCN-031 — 각 줄의 문장과 관련 요구는 `upstream/scenarios.md`와 `verification.md`의 같은 ID
- P-SCN-016 계약 '입력 제약' 표의 줄마다 그 코드로 답하고 아무것도 바뀌지 않는다 (F02-FR-003, F02-FR-004)
- P-SCN-017 취소 API는 계약의 오류 코드로만 답하고 환불 상태를 `PENDING`·`SUCCEEDED`로만 보인다 (F02-FR-001, F02-FR-009)
- P-SCN-022 같은 취소를 새 취소 멱등 키로 다시 보내면 다른 취소로 받되, 남은 수량이나 승인 금액을 넘는 취소는 거부된다 (F02-FR-002, F02-FR-004)

## 구현 지시

1. 검증 대상의 시나리오를 먼저 테스트로 옮긴다. 시나리오와 `docs/spec-harness/implementations/F02-v6-payment-refund/verification.md`가 적은 값·경계·확인 방법을 그대로 쓰고, 기존 테스트 구조에 맞춰 둔다.
2. `CancelPaidOrderService`가 `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md` 판정 순서 표대로 판정한다. 주문 행을 회원 번호 조건으로 잠그고, 그 뒤 처음 하는 읽기로 `(회원 번호, 취소 멱등 키)`의 회원 환불을 찾는다. 다른 주문이거나 다른 요청이면 `CANCEL_IDEMPOTENCY_KEY_CONFLICT`, 같은 요청이면 그 환불의 결과를 돌려준다. 같은 요청인지는 `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md` '주문 취소 요청 대조' 표로 가린다. 품목을 고르지 않은 요청과 같은 품목을 모두 고른 요청은 다른 요청이다. 다른 주문인지는 환불의 결제를 읽어 그 주문 번호로 가린다.
3. 입력 검사(판정 순서 2)는 `INVALID_REQUEST`를 내는 조건만 본다. `Idempotency-Key`가 없거나 비었거나 64자를 넘음, 주문 번호가 양의 정수가 아님, 품목 번호가 없거나 양의 정수가 아님, 수량이 없거나 정수가 아님이다.
4. 같은 품목 두 줄, 그 주문에 없는 품목, 수량 1 미만, 남은 수량 초과는 주문을 확인한 뒤 `Order.planCancellation`(판정 순서 6)에서만 판정한다. 남의 주문이나 없는 주문에 수량 0을 실어 보내면 `ORDER_NOT_FOUND`다.
5. 오류 코드를 `docs/spec-harness/implementations/F02-v6-payment-refund/architecture.md` '오류 코드' 표대로 계약 이름으로 바꾼다. 결제 완료 주문에 확인 중인 결제가 걸린 조합은 `INTERNAL_ERROR`로 둔다.
6. 응답의 환불 상태를 `READY`·`IN_PROGRESS`·`UNKNOWN`·`MANUAL_REVIEW`는 `PENDING`으로, `SUCCEEDED`는 `SUCCEEDED`로 보인다.
7. 이 step에서는 Redis 선점과 기존 동시성 처리를 그대로 둔다. step 3이 바꾼다. 바뀐 오류 코드를 단언하는 기존 concurrency 테스트는 새 코드로 고쳐 통과시킨다.
8. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 이 작업은 "적지 않은 예외는 공통 처리를 따른다"를 승인받지 않았으므로, 설계(`docs/spec-harness/implementations/F02-v6-payment-refund/architecture.md` '오류 코드', `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md`)에 없는 예외는 공통 처리로 두지 말고 `status: blocked`로 끝내 상황을 보고한다. 공통 처리로 둔 것이 생기면 `docs/spec-harness/implementations/F02-v6-payment-refund/common-handling-checks.md`에 `- [ ]` 한 줄로 적는다.

## 주의사항

- 하지 마라: 토스 취소를 부르는 코드를 더하는 것. 이유: 보내기는 phase `3-send-and-recover`가 맡는다.
- 하지 마라: `payment/domain`·`order/domain`에 로그를 남기는 것. 이유: `docs/conventions/logging.md`가 도메인 로그를 막는다. 도메인은 에러 로그 대상인 결과를 값으로 돌려주고, 받은 서비스나 usecase가 남긴다.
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
