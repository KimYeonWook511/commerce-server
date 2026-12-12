# Step 2 — send-refund-and-member-cancel

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

환불 하나를 집어 토스로 보내고 답을 반영하는 `SendRefundUseCase`를 만들고, 회원 취소가 접수를 커밋한 뒤 바로 보낸다. 인증 실패 알림도 여기서 만든다.

## 관련 문서

- `docs/spec-harness/implementations/F02-v6-payment-refund/spec.md` — 이번 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/F02-v6-payment-refund/verification.md` — 시나리오마다 확인하는 방법
- `docs/spec-harness/implementations/F02-v6-payment-refund/upstream/scenarios.md`·`docs/spec-harness/implementations/F02-v6-payment-refund/upstream/contract.md` — 가져온 시나리오와 계약(읽기만)
- `docs/spec-harness/implementations/F02-v6-payment-refund/architecture.md` — '결제사 port', '환불 하나를 보내는 흐름', '회원 취소 흐름', '인증 실패', '알림', '동시성 정리'
- `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md` — '취소 답' 표, '상태 전이', '근거가 낡았으면 바꾸지 않는다'
- `docs/spec-harness/implementations/F02-v6-payment-refund/adr.md` — ADR-L3·L8·L13
- `ApprovePaymentUseCase` — 호출 기록을 남기는 모양

## 검증 대상

- F02-SCN-001, F02-SCN-002, F02-SCN-004, F02-SCN-006, F02-SCN-014 — API 통합 테스트로 응답과 테스트용 결제사의 취소 내역을 본다
- F02-SCN-007 같은 취소 멱등 키로 동시에 여러 번 보내도 같은 환불 금액을 받고 결제사 취소는 많아야 하나 (F02-FR-003, F02-FR-011)
- F02-SCN-030 품목을 고르지 않은 취소를 다른 취소 멱등 키로 동시에 보내면 하나만 받아들여지고 결제사 취소 금액 합이 승인 금액을 넘지 않는다 (F02-FR-002, F02-FR-004, F02-FR-005)
- F02-SCN-024의 결제사 취소 금액 합 부분 (F02-FR-002, F02-FR-011)
- F02-SCN-008, F02-SCN-011~F02-SCN-013, F02-SCN-027, F02-SCN-028 중 결제사 호출 없음 — 보내기가 생긴 뒤에도 테스트용 결제사의 취소 내역이 0건인지 phase 1의 테스트에 단언을 더한다
- P-SCN-005 중 회원 요청 흐름의 인증 실패도 알린다 (P-FR-006). 테스트용 `NotificationPort`가 받은 호출로 본다
- P-SCN-006 중 늦게 온 옛 시도의 답과 새 시도의 집기, 같은 토스 멱등 키로 다시 집은 뒤 늦게 온 앞 집기의 답, 같은 결제의 두 환불이 동시에 나가는 경우 (P-FR-007). 겹치는 쌍은 테스트용 결제사의 붙잡기 장치로 두 호출이 실제로 겹친 상태를 만든다
- P-SCN-007 승인 서킷이 열려 있으면 회원 취소는 결제사를 부르지 않고 진행 중으로 답하고 환불은 `READY`로 남는다 (P-FR-007)
- P-SCN-020 중 금액을 올리지 않은 반영과 이중 취소에 에러 로그가 남는다 (F02-FR-011)

## 구현 지시

1. 검증 대상의 시나리오를 먼저 테스트로 옮긴다. 시나리오와 `docs/spec-harness/implementations/F02-v6-payment-refund/verification.md`가 적은 값·경계·확인 방법을 그대로 쓰고, 기존 테스트 구조에 맞춰 둔다.
2. `RefundService`에 집기(`claimForSend`)·답 반영(`applyCancelAnswer`)·성립 반영 트랜잭션을 둔다. 답 반영은 `RefundRecheckPolicy`의 출력대로만 전이하고, 성립이면 `Payment.confirmRefundByPg`로 결제 행도 갱신한다. 도메인이 돌려준 "에러 로그 대상" 결과는 이 서비스가 로그로 남긴다.
3. 낙관 락 충돌은 `RefundService`가 잡지 않고 위로 던진다. 다시 시도는 트랜잭션 밖의 usecase가 서비스를 새로 불러 세 번까지 한다(`docs/conventions/optimistic-lock.md` 3.4). 세 번 다 지면 그 상태로 두고 대사가 맡는다.
4. `SendRefundUseCase`가 집기(tx) → 호출 기록 행 만들기 → `PaymentGatewayPort.cancel`(tx 밖) → 반영(tx) → 호출 기록에 결과 채우기를 한다. 승인(`ApprovePaymentUseCase`)과 같게, 기록 행을 만들지 못하면 부르지 않고, 결과 채우기가 실패하면 ERROR 로그만 남기고 반영은 그대로 둔다. 같은 키·새 키는 부르는 쪽이 넘긴다.
5. `CancelOrderUseCase`가 replay가 아니면 접수 커밋 뒤 `sendNow`를 부르고, 환불·주문·결제를 다시 읽어 응답한다. 보내기가 예외로 끝나도 응답은 받아들인 취소의 결과다. 그 예외는 ERROR 로그로 stack과 `refundId`·`orderId`를 남긴다.
6. 회원 요청 흐름은 집기 앞에 승인 서킷의 허락을 받고, 흐름이 어떻게 끝나든 돌려준다.
7. `PgAuthFailureAlert`(`payment/application/support/`)를 만들고, `NotificationPort`와 `SlackNotificationAdapter`에 인증 실패 알림 메서드를 더한다. 알림 문구와 싣지 않는 값은 `docs/spec-harness/implementations/F02-v6-payment-refund/architecture.md` '알림'이 정본이다. 다시 알리는 간격은 `RefundPostProcessPolicy`에서 받는다. 회원 요청 흐름의 인증 실패도 부른다. `NotificationPort`·`SlackNotificationAdapter`는 고치기 전에 메인이 사용자에게 알린다(`plan.md` '원칙 점검'의 규칙 문서 수정).
8. 동시 요청과 겹침은 실제 DB를 쓰는 동시성 테스트로 본다.
9. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 이 작업은 "적지 않은 예외는 공통 처리를 따른다"를 승인받지 않았으므로, 설계(`docs/spec-harness/implementations/F02-v6-payment-refund/architecture.md` '오류 코드', `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md`)에 없는 예외는 공통 처리로 두지 말고 `status: blocked`로 끝내 상황을 보고한다. 공통 처리로 둔 것이 생기면 `docs/spec-harness/implementations/F02-v6-payment-refund/common-handling-checks.md`에 `- [ ]` 한 줄로 적는다.

## 주의사항

- 하지 마라: 토스 호출을 트랜잭션 안에서 하는 것. 이유: `plan.md` '원칙 점검'의 트랜잭션 경계.
- 하지 마라: `@Transactional` 메서드 안에서 낙관 락 충돌을 잡아 다시 시도하는 것. 이유: 첫 충돌로 트랜잭션이 롤백만 할 수 있는 상태가 돼 다시 시도가 모두 실패한다.
- 하지 마라: 알림에 회원 번호·결제 키·시크릿 키·토스 응답 원본을 싣는 것. 이유: `docs/spec-harness/implementations/F02-v6-payment-refund/architecture.md` '알림'이 막는다.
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
