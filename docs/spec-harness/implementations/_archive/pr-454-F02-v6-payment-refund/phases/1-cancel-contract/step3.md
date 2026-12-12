# Step 3 — cancel-contention-rejudge

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

주문 취소의 Redis 선점을 없애고, 같은 취소 멱등 키의 유일 제약 위반이나 결제 행 낙관 락 충돌에 진 요청을 다시 판정해 계약의 코드로 답한다.

## 관련 문서

- `docs/spec-harness/implementations/F02-v6-payment-refund/spec.md` — 이번 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/F02-v6-payment-refund/verification.md` — 시나리오마다 확인하는 방법
- `docs/spec-harness/implementations/F02-v6-payment-refund/upstream/scenarios.md`·`docs/spec-harness/implementations/F02-v6-payment-refund/upstream/contract.md` — 가져온 시나리오와 계약(읽기만)
- `docs/spec-harness/implementations/F02-v6-payment-refund/architecture.md` — '회원 취소 흐름', '동시성 정리', '오류 코드'
- `docs/spec-harness/implementations/F02-v6-payment-refund/adr.md` — ADR-L4
- `docs/conventions/optimistic-lock.md`·`docs/conventions/exception.md`·`docs/conventions/package-structure.md`

## 검증 대상

- F02-SCN-024 한 주문에 서로 다른 취소 멱등 키로 부분취소를 동시에 보내면 받아들여진 환불 금액 합이 승인 금액을 넘지 않고 남은 수량을 넘는 요청은 거부된다 (F02-FR-002, F02-FR-011). 결제사 취소 금액 합은 phase 3이 본다
- P-SCN-008 같은 취소 멱등 키의 유일 제약 위반이나 결제 행 낙관 락 충돌에 진 요청은 다시 판정해 계약의 코드로 답하고, 세 번 다 지면 `INTERNAL_ERROR`로 답하며 아무것도 바뀌지 않는다 (P-FR-008)

## 구현 지시

1. 검증 대상의 시나리오를 먼저 테스트로 옮긴다. 시나리오와 `docs/spec-harness/implementations/F02-v6-payment-refund/verification.md`가 적은 값·경계·확인 방법을 그대로 쓰고, 기존 테스트 구조에 맞춰 둔다.
2. `ContentionRetry`를 `payment/application/support/`에서 `common/`으로 옮긴다. "경합에 졌는지"의 판정과 다 졌을 때 던질 예외는 부르는 흐름이 넘긴다. common이 도메인 코드를 참조하지 않게 한다(`commonIsLeaf`).
3. `CancelOrderUseCase`가 Redis 선점 없이 `ContentionRetry`로 `CancelPaidOrderService`를 감싼다. 진 것은 `DuplicateRefundRequestException`과 결제 행 낙관 락 충돌이다. 세 번 다 지면 주문 오류 코드에 원인별 상수를 두고, 응답 코드는 `INTERNAL_ERROR`로 답한다. `CommonErrorCode`는 고치지 않는다.
4. `DuplicateRefundRequestException`이 `RuntimeException`을 직접 상속하고 응답 코드를 갖지 않게 한다.
5. `RedisOrderIdempotencyStore`의 취소 선점 메서드와 `ORDER_CANCEL_IN_PROGRESS`를 지운다.
6. 경합은 실제 DB를 쓰는 동시성 테스트로 본다. 같은 주문끼리 겹치면 주문 행 잠금이 먼저 막아 유일 제약에 닿지 않는다. 그래서 유일 제약 경로는 같은 회원의 서로 다른 주문에 같은 취소 멱등 키를 동시에 보내 만든다. 결제 행 경로는 같은 결제 행을 고치는 다른 흐름과 겹치게 한다. 세 번 다 지는 경우는 경합을 주입해 만든다.
7. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 이 작업은 "적지 않은 예외는 공통 처리를 따른다"를 승인받지 않았으므로, 설계(`docs/spec-harness/implementations/F02-v6-payment-refund/architecture.md` '오류 코드', `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md`)에 없는 예외는 공통 처리로 두지 말고 `status: blocked`로 끝내 상황을 보고한다. 공통 처리로 둔 것이 생기면 `docs/spec-harness/implementations/F02-v6-payment-refund/common-handling-checks.md`에 `- [ ]` 한 줄로 적는다.

## 주의사항

- 하지 마라: 대역으로 바꾼 단위 테스트만으로 경합 결과를 통과시키는 것. 이유: 실제 트랜잭션·잠금 거동을 재현하지 못한다.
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
