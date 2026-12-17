# Step 3 — foreign-cancel-detection

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

토스 결제 조회 결과에서 서버가 보내지 않은 취소가 있는지 가려 `PgRefundLookup`에 싣는다. 판별은 `Refund.isSentByServer` 하나로 하고, 테스트용 결제사도 같은 함수를 쓴다. 토스 취소 요청에 잔액 확인 값을 실을 수 있게 한다.

## 관련 문서

> 구현 전에 **읽을** 문서. 확인할 대상은 아래 `## 검증 대상`에 적는다.

- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/spec.md` — 이번 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/verification.md` — 시나리오마다 확인하는 방법
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/scenarios.md`·`docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/contract.md` — 가져온 시나리오와 계약(읽기만)
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/data-model.md` — '이 환불의 결제사 취소와 서버가 보내지 않은 취소'
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/architecture.md` — '토스 호출'
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/adr.md` — ADR-L5, ADR-L10
- `docs/payment-gateway/toss-sandbox.md` — 토스 취소 사유와 조회 응답을 잰 기록
- `docs/payment-gateway/toss-sandbox/2026-12-17-sixth.jsonl` — 잔액 확인 값(`refundableAmount`)을 실은 취소를 잰 원본 기록

## 검증 대상

- 서버가 보낸 취소는 사유가 `[RF-`로 시작하고, 사유가 `[RF-`로 시작하지 않는 취소가 상태와 관계없이 하나라도 있으면 서버가 보내지 않은 취소가 있다 (P-FR-004). 토스 응답 모양으로 판정하는 단위 테스트와, 테스트용 결제사에 상점관리자 직접 취소를 흉내 낸 취소를 넣은 조회로 확인한다
- P-SCN-014 중 요청 모양: 잔액 확인 값이 있으면 토스 취소 요청에 `refundableAmount`로 실리고, 없으면 실리지 않는다. 테스트용 결제사는 잔액 확인 값이 지금 잔액과 다르면 취소하지 않고 `NOT_MATCHES_REFUNDABLE_AMOUNT`로 답한다 (P-FR-004)
- P-SCN-014 중 토스 테스트 환경: 맞는 잔액을 실은 취소는 성립하고 옛 잔액을 실은 취소는 거절되며, 잔액 확인 값 없이 보낸 키에 값을 실어 같은 키로 다시 보내면 처음 답이 돌아오고, 상점관리자처럼 직접 보낸 취소는 서버가 보내지 않은 취소로 나온다. 결제사 sandbox 테스트로 쓰기만 하고 이 step의 AC로는 돌리지 않는다. phase 1이 끝나면 사용자가 직접 돌리고, 통과하기 전에는 phase 2를 시작하지 않는다 (P-FR-004)
- 기존 환불 대사의 조회 결과 해석 동작 유지, 자동 흐름의 취소 요청에 `refundableAmount`가 실리지 않는 기존 동작 유지

## 구현 지시

1. 검증 대상의 시나리오를 먼저 테스트로 옮긴다. 시나리오와 `docs/spec-harness/implementations/F02-v8-refund-admin-retry/verification.md`가 적은 값·경계·확인 방법을 그대로 쓰고, 기존 테스트 구조에 맞춰 둔다.
2. `Refund.isSentByServer(cancelReason)`를 도메인 함수로 둔다. 서버가 보내는 취소 사유를 만드는 곳과 같은 접두사를 쓴다.
3. `PgRefundLookup`에 서버가 보내지 않은 취소가 있는지를 더하고, `TossCancelClassifier`가 그 함수로 채운다.
4. 테스트용 `FakePaymentGateway`가 조회 결과에 같은 함수로 이 값을 싣고, 사유가 `[RF-`로 시작하지 않는 취소를 결제에 넣는 길을 둔다.
5. `PgCancelRequest`에 잔액 확인 값(없으면 비움)을 더하고, `TossClient.cancel`은 값이 있을 때만 `refundableAmount`로 싣는다. `TossClient.cancel`의 '남은 금액은 싣지 않는다' 주석은 자동 흐름이 싣지 않는 까닭만 남게 고친다. 자동 흐름(`SendRefundUseCase`)은 값을 비운 채 보낸다. `FakePaymentGateway`는 같은 키면 잔액을 보기 전에 처음 답을 그대로 돌려주고, 새 키에서 잔액 확인 값이 지금 잔액과 다르면 취소하지 않고 `NOT_MATCHES_REFUNDABLE_AMOUNT`로 답하며, 조회와 취소 사이에 취소를 끼워 넣는 길을 둔다. `NOT_MATCHES_REFUNDABLE_AMOUNT` 답을 가르는 `TossCancelClassifier`는 바꾸지 않는다.
6. `TossPaymentGatewayAdapterCancelSandboxTest`에 새 결제 키 하나로 아래 갈래를 더한다. 맞는 잔액을 실은 부분 취소는 성립하고, 취소 전 잔액을 실은 다음 취소는 판단할 수 없음(`CLAIMED_CANCELED`)으로 나오고, 그 뒤 다시 조회한 잔액과 이 환불의 취소는 바뀌지 않는다. 잔액 확인 값 없이 보낸 취소와 같은 키로 값을 실어 다시 보내면 처음 답과 같은 취소가 돌아오고 취소가 늘지 않는다. 자동 흐름이 보낸 키를 운영자 환불이 같은 키로 다시 보내는 경우다. 사유가 `[RF-`로 시작하지 않는 취소를 토스에 직접 보낸 뒤 조회하면 서버가 보내지 않은 취소가 있다고 나온다. 이 테스트는 쓰기만 하고 돌리지 않는다. phase 1 뒤 사용자가 결제 키를 받아 손으로 돌린다.
7. 서버가 보내지 않은 취소가 있는지를 쓰는 판정은 phase 2의 운영자 환불이 만든다. 자동 흐름의 판정은 바꾸지 않는다.
8. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 이 작업은 환불, 곧 돈이 오가는 흐름이라 설계(`docs/spec-harness/implementations/F02-v8-refund-admin-retry/architecture.md`, `docs/spec-harness/implementations/F02-v8-refund-admin-retry/data-model.md`)에 없는 예외를 찾으면 공통 처리로 두지 말고 `status: blocked`로 끝내 상황을 보고한다. `docs/spec-harness/implementations/F02-v8-refund-admin-retry/spec.md` Clarifications의 '운영자 환불 중 계약에 없는 예외'는 실행 중 예상하지 못한 오류를 따로 잡지 않고 `GlobalExceptionHandler`에 맡긴다는 뜻이고, 구현 중 찾은 예외를 묻지 않고 공통 처리로 둬도 된다는 허락이 아니다. blocked로 보고한 뒤 사용자가 공통 처리로 두라고 한 예외는 `docs/spec-harness/implementations/F02-v8-refund-admin-retry/common-handling-checks.md`에 `- [ ]` 한 줄로 적는다.

## 주의사항

- 하지 마라: 토스 호출을 트랜잭션 안에서 하는 것. 이유: `docs/spec-harness/implementations/F02-v8-refund-admin-retry/plan.md` '원칙 점검'의 트랜잭션 경계.
- 하지 마라: `@Transactional` 메서드 안에서 낙관 락 충돌을 잡아 다시 시도하는 것. 이유: 첫 충돌로 트랜잭션이 롤백만 할 수 있는 상태가 돼 다시 시도가 모두 실패한다(`docs/conventions/optimistic-lock.md`).
- 하지 마라: `payment/domain`에 로그를 남기는 것. 이유: `docs/conventions/logging.md`가 도메인 로그를 막는다.
- 하지 마라: `docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드·테스트 이름·주석에 `F02-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: spec은 작업 뒤 `_archive`로 옮겨져 ID가 뜻을 잃는다(`CLAUDE.md` 핵심 규칙 4). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 실제 토스 API나 실제 Slack webhook을 부르는 것, `.env*`의 값을 읽어 로그·출력에 내는 것. 이유: 실제 결제사·Slack 호출은 사용자에게 먼저 물어야 하고, 비밀 값은 화면·로그에 내지 않는다.
- 하지 마라: spec 문서와 지금 코드가 어긋날 때 한쪽을 골라 메우는 것. 이유: 결제·환불은 위험영역이라 가정으로 메우지 않는다. `status: blocked`로 끝내고 어긋난 곳을 보고한다.
- 하지 마라: 자동 흐름(발송·대사)이 서버가 보내지 않은 취소를 보고 다르게 판정하게 바꾸는 것. 이유: 이번 설계는 운영자 환불에서만 쓴다. 자동 흐름의 위험은 가져온 기능 spec 가정이 받아들였다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew batchTest
./gradlew concurrencyTest
```
