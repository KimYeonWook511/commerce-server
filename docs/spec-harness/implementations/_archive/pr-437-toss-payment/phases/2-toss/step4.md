# Step 4 — approval-request

## 목표

승인 요청 API, 승인 확정(`PaymentApprovalService`), 다시 확인(`ResolveLookupUseCase`)을 설계대로 만든다. 경합에 지면 ADR-L9대로 다시 판정하고, 대사 배치의 한 건 처리를 같은 다시 확인으로 채운다.

## 관련 문서

- `docs/spec-harness/implementations/toss-payment/spec.md` — 맡는 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/toss-payment/verification.md` — 시나리오별 확인 방법(이 step의 검증 대상 행)
- `docs/spec-harness/implementations/toss-payment/upstream/` — 가져온 기능 spec. 읽기만 한다
- `docs/spec-harness/implementations/toss-payment/architecture.md` '승인 요청 흐름', '다시 확인 흐름', '동시성 정리', '서킷'
- `docs/spec-harness/implementations/toss-payment/data-model.md` '받아들일 수 있는 승인 판정', '다시 확인한 답으로 정하는 규칙', '요청을 받을 때 판정'
- `docs/spec-harness/implementations/toss-payment/adr.md` ADR-L6, ADR-L7, ADR-L9, ADR-L10
- `docs/spec-harness/implementations/toss-payment/common-handling-checks.md`
- `docs/conventions/optimistic-lock.md` '두 tx 단위작업을 한 tx로 묶을 때'
- `docs/conventions/testing.md` '동시성 테스트 작성 규칙'
- `docs/conventions/exception.md` '공통 처리를 먼저 고른다'
- `docs/conventions/logging.md` '흐름이 잡아 삼켜 끝단에 닿지 않는 예외'

## 검증 대상

- F01-SCN-003, 005, 006, 007, 008, 009, 010, 011, 012, 015, 016, 021, 022, 023, 024, 025, 026, 027, 032, 033, 034, 035, 038, 039, 040, 042, 043, 044, 045, 047, 049, 050, 051, 053, 054, 061(API 응답), 065, 066, 067, 068, 069, 070, 071, 073(API 응답), 074, 075(API 응답), 077(API 응답) — `verification.md` 각 행의 확인 방법대로
- P-SCN-001 같은 시도에 승인 요청 둘이 동시에 와도 승인 호출은 한 번
- P-SCN-002 요청 안의 다시 확인과 대사가 겹쳐도 결과는 하나이고 환불 접수는 한 번. 번호에 맞는 시도가 없는 다른 번호 승인을 함께 받아도 운영자 알림은 하나
- P-SCN-007 중 통합·슬라이스: 200자 결제 키, 본문 `paymentKey` 1자·200자·201자
- P-SCN-008 받아들이지 않음으로 접수한 환불은 결제사로 나가지 않는다
- P-SCN-010 중 통합: 열린 서킷의 503, 요청 안의 다시 확인은 막히고 대사는 서킷과 상관없이 조회, 허락을 받고 부르지 않고 끝난 승인 요청 뒤 남은 허락 0
- P-SCN-013 승인 요청과 주문 만료가 겹치면 `ORDER_NOT_PAYABLE`
- P-SCN-014 승인 요청과 새 결제 시작이 겹치면 하나만 이긴다
- P-SCN-016 드러난 다른 번호의 승인과 그 시도 자신의 승인 확정이 겹쳐도 하나로 끝난다
- P-SCN-017 중 통합: 승인이 아닌 답을 받은 시도는 확인 중으로 남는다
- P-SCN-019 중 통합: 판단할 수 없는 답의 문구가 10분 뒤 실패의 거절 사유로 보인다
- P-SCN-021 결제사를 부른 뒤의 반영이 경합·락 대기·커밋에 실패해도 시도는 확인 중이고 대사가 끝낸다. `markUnknown` 커밋 실패는 그 자리의 다시 확인으로 끝나고, 호출 기록 결과 쓰기 실패는 판정과 응답을 바꾸지 않는다
- P-SCN-022 중 통합·동시성: `CANCELED` 답의 완료와 알림 많아야 한 번, 환불 행 없음, 주문 결제 완료

## 구현 지시

1. 이 step의 `## 검증 대상` 시나리오를 테스트로 옮기는 것부터 시작한다. 시나리오와 `verification.md`가 적은 값·경계를 그대로 쓴다. 테스트를 어느 클래스에 어떤 이름으로 둘지는 기존 테스트 구조에 맞춘다.
2. `POST /payments/{paymentNumber}/approve`(본문 `paymentKey` 1~200자, `amount` 양의 정수)와 그 흐름을 맡는 `ApprovePaymentUseCase`를 둔다. 흐름은 `architecture.md` '승인 요청 흐름' 그대로다. 요청을 받을 때의 판정은 `ApprovalRequestPolicy`, 결제창 금액이 다를 때의 실패는 `failBeforeCall`, 호출 직전 전이는 `markInProgress`, 승인 답의 반영은 `decline`·`markUnknown`·승인 확정이다. 트랜잭션 안에서 토스를 부르지 않는다.
3. 승인 확정은 `PaymentApprovalService.complete(paymentId, orderId, PgApproval)`와 `completeOtherAndFail(otherPaymentId, otherOrderId, paymentId, PgApproval)`가 각각 한 트랜잭션으로 맡는다. 주문 행을 잠근 뒤 처음으로 결제를 읽고, 시도가 잠근 주문의 것인지 `Payment.belongsTo`로 본다(아니면 `IllegalStateException`, 다시 판정하지 않는다). 두 메서드 각각 다른 주문 id를 넘기면 거부되고 아무것도 바뀌지 않는지 통합 테스트로 본다. `ApprovalAcceptance`의 답이 완료면 `succeed`와 그 주문의 `completePayment`를, 받아들이지 않음이면 `reject`와 환불 저장을 하고 `ApprovalDecision`을 돌려준다. 상대 시도가 없으면 변경 없음이다. 결제 상태로 미리 돌아가는 분기(지금 `complete`의 SUCCEEDED면 그냥 돌아가는 것)를 지우고, 끝난 시도인지는 `ApprovalAcceptance`가 정한다. `failByRevealedOther`가 거짓을 돌려주면 이 시도는 이미 끝났으므로 바꾸지 않는다. `completeOtherAndFail`은 상대 시도에 대한 답과 이 시도를 바꿨는지를 함께 돌려준다. 승인 답이 이 시도의 것인지는 `Payment.isApprovalOf`로 가른다.
4. `ResolveLookupUseCase`는 `architecture.md` '다시 확인 흐름' 그대로다. 보내기 직전의 시각을 읽고, 승인 요청 안에서만 서킷 허락을 받는다. `PgLookupVerdict`의 할 일을 각자의 트랜잭션에서 낙관 락으로 커밋한다. 답이 승인 뒤 취소됨이고 승인 확정이 완료를 돌려줬으면 커밋 뒤 `NotificationPort`로 알린다. 번호에 맞는 시도가 없을 때의 알림은 `completeOtherAndFail`이 이 시도를 바꿨다고 돌려줬을 때만 커밋 뒤에 보낸다.
5. `ReconcilePaymentUseCase`의 한 건 처리를 `ResolveLookupUseCase` 호출로 채운다. 대상(UNKNOWN, 승인 요청 시각에서 유예 30초가 지난 IN_PROGRESS)·간격표·밀림 알림(대사 대상이 임계 개수를 넘으면 운영자에게 보내는 지연 알림)은 '다시 확인 흐름' 아래 표대로다. 대사는 서킷을 거치지 않는다.
6. 경합에 진 경우의 처리는 ADR-L9를 빠짐없이 따른다. 다시 하는 실패는 낙관 락 충돌과 새로 읽은 행에서 할 수 없는 전이뿐이고, 데드락과 락 대기 시간 초과는 다시 하지 않는다. 판정은 많아야 세 번, 사이에 10~50ms 무작위 대기다. 루프는 1-groundwork step 4가 만든 `ContentionRetry`를 다시 쓰고 새로 만들지 않는다. 할 수 없는 전이의 신호와 다시 하지 않는 `IllegalStateException`은 ADR-L9 '결정 내용'대로 가른다. 결제사를 부르기 전에 지면 부르지 않고 요청 판정부터 다시 하며, 다 졌거나 다시 하지 않는 실패(락 대기 시간 초과, 그 밖의 커밋 실패)를 만나면 `INTERNAL_ERROR`다. 결제사를 부른 뒤의 반영은 같은 답으로 다시 판정하고 바꿀지는 도메인이 정하며, 다 졌거나 다시 하지 않는 실패를 만나면 확인 중으로 두고 지금 상태를 200으로 답한다. `markUnknown`을 커밋하지 못해도 답을 받았으면 그 자리의 다시 확인은 한다(`architecture.md` '승인 요청 흐름' 9). 회원 결제 요청은 낙관 락 충돌을 409로 내보내지 않는다. 예외 변환과 로그 레벨은 `architecture.md` '다 졌을 때의 예외와 로그'대로다.
7. `verification.md`의 '통합'은 테스트가 답을 정하는 가짜 결제사 port로, '동시성'은 `concurrency` 태그로 실제 경합을 만든다. 동시성 시나리오마다 진 쪽이 이긴 쪽 커밋 전에 읽는 순서와 뒤에 읽는 순서를 둘 다 만든다. 가짜 결제사는 받은 승인 호출 수와 승인한 결제 번호를 모아 대조할 수 있어야 한다. 가짜 서킷 허락은 아직 돌려받지 못한 허락 수를 셀 수 있어야 한다. 승인 답을 받은 뒤의 호출 기록 결과 쓰기는 판정 반영과 다른 트랜잭션에서 하고, 그 쓰기가 실패해도 승인 확정과 200이 그대로인지 통합 테스트로 본다(`architecture.md` '승인 요청 흐름').

## 주의사항

- 하지 마라: 설계 문서에 없는 예외를 임의로 처리하지 마라. 돈이 오가는 흐름이나 위험영역에 닿거나, 기능 spec·계약과 부딪히거나, 돈·데이터·권한에 피해가 남으면 `status: blocked`로 끝낸다. 그 밖에는 공통 처리(`GlobalExceptionHandler`)에 맡기고 `docs/spec-harness/implementations/toss-payment/common-handling-checks.md`에 `- [ ]` 한 항목으로 상황과 피해가 없다고 본 이유를 적는다. 이유: 기록 없이 공통 처리로 넘어간 예외는 머지 전 확인에 잡히지 않는다(`docs/conventions/exception.md` '공통 처리를 먼저 고른다').
- 하지 마라: `upstream/`과 기능 spec 저장소를 고치지 마라. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드 주석·테스트 이름에 `F01-…`·`P-SCN-…`·`ADR-L…` 같은 식별자를 남기지 마라. 이유: 작업이 끝나면 뜻을 잃는다(`CLAUDE.md` 핵심 규칙). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 루트 문서(`docs/api-spec.md`·`docs/db-schema.md`·`docs/architecture.md`·`docs/adr/`·`docs/conventions/`)를 고치지 마라. 이유: Root Sync 단계에서 한 번에 고친다.
- 하지 마라: 시크릿 키·실제 결제 키·카드 정보를 코드·테스트·설정 파일에 넣지 마라. 이유: 저장소에 남는다. 실행 중 로그의 결제 키 MDC는 `docs/conventions/logging.md`를 따른다. 테스트는 가짜 값을 쓴다.
- 하지 마라: 승인을 다시 보내지 마라. 결과를 모르는 승인은 결제 키 조회로만 확정한다. 이유: 승인이 두 번 나가면 결제사 쪽 결제와 시도가 일대일이 아니다(ADR-L6).
- 하지 마라: `PaymentApprovalService`가 다른 tx 서비스를 부르게 하지 마라. 이유: 두 시도에 걸친 확정이 한 트랜잭션이어야 한다(ADR-L7).
- 하지 마라: 밖에서 취소된 결제를 환불이나 주문 취소로 반영하지 마라. 이유: 환불 기능이 정할 일이라 이번에는 알리기만 한다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew concurrencyTest
./gradlew batchTest
```
