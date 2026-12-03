# Step 3 — start-and-status-api

## 목표

결제 시작 응답을 계약의 `Payment` 형태로 바꾸고 결제 상태 조회 API를 둔다. 결제 API의 오류 코드를 계약 오류 표의 이름만 남긴다.

## 관련 문서

- `docs/spec-harness/implementations/toss-payment/spec.md` — 맡는 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/toss-payment/verification.md` — 시나리오별 확인 방법(이 step의 검증 대상 행)
- `docs/spec-harness/implementations/toss-payment/upstream/` — 가져온 기능 spec. 읽기만 한다
- `docs/spec-harness/implementations/toss-payment/api-spec.md`
- `docs/spec-harness/implementations/toss-payment/architecture.md` '결제 시작 흐름', '결제 상태 조회 흐름', '오류 코드'
- `docs/spec-harness/implementations/toss-payment/data-model.md` '바깥에 보이는 상태'
- `upstream/openapi.yaml`, `upstream/contract.md`

## 검증 대상

- F01-SCN-001 중 API 응답: 결제 시작이 결제 번호와 결제 금액을 돌려준다
- F01-SCN-013 결제 대기가 있는 주문의 새 결제 시작은 새 번호를 받고 앞 시도는 중단이 된다
- F01-SCN-018 같은 키의 시도가 끝났거나 주문이 결제 완료·결제할 수 없으면 그 상태를 받는다
- F01-SCN-028 자기 결제 번호로 조회하면 지금 상태가 돌아오고 실패와 받아들이지 않음이 구분된다
- F01-SCN-030 결제 완료 주문의 결제 시작은 만료 시점이 지났어도 `ORDER_ALREADY_PAID`
- F01-SCN-031 결제할 수 없는 주문의 결제 시작은 `ORDER_NOT_PAYABLE`이고 결제 대기였던 시도는 중단으로 조회된다
- F01-SCN-041 결제 시작에 네이버페이 직연동을 고르면 `PAYMENT_PG_NOT_SUPPORTED`
- F01-SCN-047 중 조회: 남의·없는 결제 번호 조회는 같은 `PAYMENT_NOT_FOUND`

## 구현 지시

1. 이 step의 `## 검증 대상` 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오와 `verification.md`가 적은 값·경계를 그대로 쓴다. 테스트를 어느 클래스에 어떤 이름으로 둘지는 기존 테스트 구조에 맞춘다.
2. 결제 시작 응답 `data`를 `Payment`의 필드(`paymentNumber`, `status`, 있으면 `failureReason`·`refundAmount`)에 `amount`(시도에 저장된 금액)를 더한 것으로 바꾼다. 응답 DTO는 `PaymentView`이고 `Payment.visibleState`에서 옮긴다. 없는 필드는 내보내지 않는다.
3. 결제 시작 본문의 `provider`가 없으면 `INVALID_REQUEST`, `TOSSPAYMENTS`가 아니면 `PAYMENT_PG_NOT_SUPPORTED`다.
4. `GET /payments/{paymentNumber}`를 둔다(`GetPaymentUseCase`). 경로 값이 6~64자 `[A-Za-z0-9_=-]`가 아니거나 회원의 시도가 아니면 `PAYMENT_NOT_FOUND`다. 결제사를 부르지 않는다.
5. `PaymentErrorCode`에서 계약 오류 표에 없는 코드(`PAYMENT_REQUEST_IN_PROGRESS`, `PAYMENT_ORDER_EXPIRED`, `PAYMENT_APPROVAL_FAILED`, `PAYMENT_AMOUNT_MISMATCH`, `PAYMENT_KEY_MISMATCH`, `PAYMENT_DUPLICATE` 등)를 지우고 남은 코드의 응답 `code`를 계약 이름 그대로 둔다. 같은 이름의 종결 코드는 그대로다.

## 주의사항

- 하지 마라: 설계 문서에 없는 예외를 임의로 처리하지 마라. 돈이 오가는 흐름이나 위험영역에 닿거나, 기능 spec·계약과 부딪히거나, 돈·데이터·권한에 피해가 남으면 `status: blocked`로 끝낸다. 그 밖에는 공통 처리(`GlobalExceptionHandler`)에 맡기고 `docs/spec-harness/implementations/toss-payment/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다. 이유: 기록 없이 공통 처리로 넘어간 예외는 머지 전 확인에 잡히지 않는다(`docs/conventions/exception.md` '공통 처리를 먼저 고른다').
- 하지 마라: `upstream/`과 기능 spec 저장소를 고치지 마라. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드 주석·테스트 이름에 `F01-…`·`P-SCN-…`·`ADR-L…` 같은 식별자를 남기지 마라. 이유: 작업이 끝나면 뜻을 잃는다(`CLAUDE.md` 핵심 규칙). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 루트 문서(`docs/api-spec.md`·`docs/db-schema.md`·`docs/architecture.md`·`docs/adr/`·`docs/conventions/`)를 고치지 마라. 이유: Root Sync 단계에서 한 번에 고친다.
- 하지 마라: 시크릿 키·실제 결제 키·카드 정보를 코드·테스트·설정 파일에 넣지 마라. 이유: 저장소에 남는다. 실행 중 로그의 결제 키 MDC는 `docs/conventions/logging.md`를 따른다. 테스트는 가짜 값을 쓴다.
- 하지 마라: 응답에 계약에 없는 필드(결제창 값, 결제사 결제 키 등)를 싣지 마라. 이유: `upstream/openapi.yaml`이 형태의 정본이다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
# expect: 1
grep -rnE 'PAYMENT_REQUEST_IN_PROGRESS|PAYMENT_ORDER_EXPIRED|PAYMENT_APPROVAL_FAILED' src/main/java/com/commerce/payment/domain/exception
```
