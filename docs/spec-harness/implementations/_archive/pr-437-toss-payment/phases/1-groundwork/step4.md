# Step 4 — payment-start-redecide

## 목표

결제 시작의 Redis 선점을 지우고, 같은 키·같은 주문의 동시 도착을 DB 유일 제약으로 받아 처음부터 다시 판정한다. 결제 시작 판정을 도메인 정책 `PaymentStartPolicy`로 옮기고 계약의 오류 코드로 답한다.

## 관련 문서

- `docs/spec-harness/implementations/toss-payment/spec.md` — 맡는 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/toss-payment/verification.md` — 시나리오별 확인 방법(이 step의 검증 대상 행)
- `docs/spec-harness/implementations/toss-payment/upstream/` — 가져온 기능 spec. 읽기만 한다
- `docs/spec-harness/implementations/toss-payment/adr.md` ADR-L3, ADR-L9
- `docs/spec-harness/implementations/toss-payment/architecture.md` '결제 시작 흐름'
- `docs/spec-harness/implementations/toss-payment/data-model.md` '요청을 받을 때 판정'
- `docs/conventions/optimistic-lock.md` 'retry — skip과 같은 기준'
- `docs/conventions/exception.md` '유일 제약 위반을 도메인 예외로 바꾸는 경우', '공통 처리를 먼저 고른다'
- `docs/conventions/logging.md` '흐름이 잡아 삼켜 끝단에 닿지 않는 예외'
- `docs/conventions/testing.md` '동시성 테스트 작성 규칙'

## 검증 대상

- F01-SCN-017 같은 결제 멱등 키로 다시·동시에 보내도 같은 결제 번호를 받고 그 시도는 중단되지 않는다 (F01-FR-001)
- F01-SCN-019 시도에 묶인 결제 멱등 키에 다른 주문을 실으면 거부된다
- F01-SCN-020 다른 회원이 같은 결제 멱등 키를 쓰면 새 결제 번호가 돌아온다
- F01-SCN-014 확인 중인 시도가 있는 주문의 새 결제 시작은 결과 확인 중이라는 거부를 받는다
- F01-SCN-046 남의 주문이나 없는 주문의 결제 시작은 같은 `ORDER_NOT_FOUND`를 받는다
- F01-SCN-048 다른 회원이 쓴 결제 멱등 키에 그 회원의 주문을 실으면 F01-SCN-046과 같은 응답을 받는다
- F01-SCN-052 만료 시점이 지났지만 확인 중인 시도가 있는 주문은 `PAYMENT_RESULT_PENDING`을 받는다
- P-SCN-020 `Idempotency-Key` 헤더가 없거나 64자를 넘으면 주문을 찾기 전에 `INVALID_REQUEST`다 (없음, 1자, 64자, 65자)

## 구현 지시

1. 이 step의 `## 검증 대상` 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오와 `verification.md`가 적은 값·경계를 그대로 쓴다. 테스트를 어느 클래스에 어떤 이름으로 둘지는 기존 테스트 구조에 맞춘다.
2. `PaymentIdempotencyStore`와 `RedisPaymentIdempotencyStore`, 결제 시작에서 그것을 부르던 코드를 지운다.
3. 결제 테이블의 유일 제약 위반(접두어 `uk_payment_`, `docs/conventions/exception.md` 유일 제약 표)은 persistence adapter가 `DuplicatePaymentAttemptException`으로 바꾼다. 이 예외는 `RuntimeException`을 직접 상속하고 오류 코드를 갖지 않으며, 결제 시작 usecase가 언제나 잡는다.
4. 도메인 정책 `PaymentStartPolicy(orderPaid, activeAttempt, orderUnpayable)`를 두고 domain enum(이미 결제됨, 결과 대기, 결제 불가, 새 시도)을 돌려준다. usecase가 그것을 `ORDER_ALREADY_PAID`·`PAYMENT_RESULT_PENDING`·`ORDER_NOT_PAYABLE`이나 다음 단계로 옮긴다. `orderUnpayable`은 step 3의 `Order.isUnpayable`로 구한다. 이를 대신한 `Order.checkPayable`을 지운다.
5. 판정 순서는 `architecture.md` '결제 시작 흐름'에서 입력 검사부터 앞 시도를 끝내고 새 시도를 만드는 데까지다. 단 그 입력 검사 중 `provider`가 `TOSSPAYMENTS`인지는 이 step에서 보지 않는다. 이 phase 끝까지 네이버페이 결제가 동작해야 한다. 주문 없음은 `ORDER_NOT_FOUND`, 같은 키의 다른 주문은 `PAYMENT_IDEMPOTENCY_KEY_CONFLICT`다. 이 코드들을 결제 오류 코드(`PaymentErrorCode`)에 둔다. 같은 이름의 주문 API 코드는 바꾸지 않는다.
6. 트랜잭션 밖의 usecase가 트랜잭션 단위 작업을 통째로 다시 부른다. 루프·횟수·대기는 다음 phase의 승인 요청과 다시 확인도 함께 쓰므로 `payment/application/support/ContentionRetry` 한 벌에 두고(`Service`를 붙이지 않는다), `ArchitectureRulesTest`의 application 하위 패키지 설명에 `support`가 있는지 맞춘다. 새로 읽은 행에서 할 수 없는 전이는 `PaymentException(PAYMENT_STATUS_TRANSITION_NOT_ALLOWED)`로 알아본다(ADR-L9). 다시 하는 실패, 횟수와 대기, 다 졌거나 다시 하지 않는 실패를 만났을 때의 처리는 ADR-L9를 빠짐없이 따른다. 결제 시작에서 다시 하는 실패는 유일 제약 위반, 앞 시도의 낙관 락 충돌, 새로 읽은 행에서 할 수 없는 전이뿐이다. 데드락과 락 대기 시간 초과는 다시 하지 않고 공통 처리에 맡긴다. 다 지면 `CustomException(CommonErrorCode.INTERNAL_ERROR, 마지막 예외)`를 던진다. 다시 판정해 풀린 경합은 INFO로 남긴다(`architecture.md` '다 졌을 때의 예외와 로그').
7. `PaymentService.yieldActiveSlot`의 상태 분기(`PAYMENT_RESULT_PENDING`·`PAYMENT_DUPLICATE`·`PAYMENT_STATUS_TRANSITION_NOT_ALLOWED`를 던지는 것)를 지운다. 앞 시도를 끝내는 전이는 READY만 받고, 다시 읽은 앞 시도가 READY가 아니어서 거부되면 6의 다시 판정으로 간다. 판정은 `PaymentStartPolicy` 한 곳에서만 한다.
8. `Idempotency-Key` 헤더는 1~64자다. 어기면 주문을 찾기 전에 `INVALID_REQUEST`다.
9. `concurrency` 태그의 통합 테스트로 실제 경합을 만들어 확인한다. 진 쪽이 이긴 쪽 커밋 전에 읽는 순서와 뒤에 읽는 순서를 경우마다 둘 다 만든다.
   - 같은 키 동시 결제 시작: 모두 같은 결제 번호다.
   - READY 시도가 이미 있는 주문에 같은 새 키로 동시 결제 시작: 모두 같은 결제 번호이고 그 새 시도는 중단되지 않는다.
   - 다른 키 동시 결제 시작: 시도가 하나만 활성이다.
   - 같은 키로 다른 주문에 동시 결제 시작: 진 쪽은 `PAYMENT_IDEMPOTENCY_KEY_CONFLICT`이고 진 쪽 주문의 앞 READY 시도는 바뀌지 않는다.
   - 승인 확정이 앞 시도를 먼저 완료로 바꾼 뒤의 결제 시작: `ORDER_ALREADY_PAID`다.

## 주의사항

- 하지 마라: 설계 문서에 없는 예외를 임의로 처리하지 마라. 돈이 오가는 흐름이나 위험영역에 닿거나, 기능 spec·계약과 부딪히거나, 돈·데이터·권한에 피해가 남으면 `status: blocked`로 끝낸다. 그 밖에는 공통 처리(`GlobalExceptionHandler`)에 맡기고 `docs/spec-harness/implementations/toss-payment/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다. 이유: 기록 없이 공통 처리로 넘어간 예외는 머지 전 확인에 잡히지 않는다(`docs/conventions/exception.md` '공통 처리를 먼저 고른다').
- 하지 마라: `upstream/`과 기능 spec 저장소를 고치지 마라. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드 주석·테스트 이름에 `F01-…`·`P-SCN-…`·`ADR-L…` 같은 식별자를 남기지 마라. 이유: 작업이 끝나면 뜻을 잃는다(`CLAUDE.md` 핵심 규칙). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 루트 문서(`docs/api-spec.md`·`docs/db-schema.md`·`docs/architecture.md`·`docs/adr/`·`docs/conventions/`)를 고치지 마라. 이유: Root Sync 단계에서 한 번에 고친다.
- 하지 마라: 시크릿 키·실제 결제 키·카드 정보를 코드·테스트·설정 파일에 넣지 마라. 이유: 저장소에 남는다. 실행 중 로그의 결제 키 MDC는 `docs/conventions/logging.md`를 따른다. 테스트는 가짜 값을 쓴다.
- 하지 마라: 결제 시작 응답 형태와 승인 흐름을 바꾸지 마라. 이유: 네이버페이 결제가 이 phase 끝까지 동작해야 하고, 응답 형태는 다음 phase가 바꾼다.
- 하지 마라: 경합에 진 결제 시작을 409 `PAYMENT_REQUEST_IN_PROGRESS`로 답하지 마라. 이유: 계약에 없는 코드다. 다시 판정해 계약의 코드로 답한다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew concurrencyTest
# expect: 1
grep -rn 'PaymentIdempotencyStore' src/main/java
# expect: 1
grep -rn 'checkPayable' src/main/java
```
