# Step 3 — dispatch-and-reconcile

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

발송 배치와 환불 대사를 만들어, 못 보낸 환불과 결과를 모르는 환불을 조회 먼저 하는 방식으로 끝낸다. 인증 실패와 밀림 알림을 붙인다.

## 관련 문서

- `docs/spec-harness/implementations/F02-v6-payment-refund/spec.md` — 이번 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/F02-v6-payment-refund/verification.md` — 시나리오마다 확인하는 방법
- `docs/spec-harness/implementations/F02-v6-payment-refund/upstream/scenarios.md`·`docs/spec-harness/implementations/F02-v6-payment-refund/upstream/contract.md` — 가져온 시나리오와 계약(읽기만)
- `docs/spec-harness/implementations/F02-v6-payment-refund/architecture.md` — '배치'의 발송 배치·환불 대사·인증 실패, '알림'의 밀림 줄, '동시성 정리'
- `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md` — '상태 전이', '조회로 정하기', '시간 규칙', '근거가 낡았으면 바꾸지 않는다'
- `docs/spec-harness/implementations/F02-v6-payment-refund/adr.md` — ADR-L8·L9
- `ReconcilePaymentUseCase` — 건마다 격리하는 루프와 밀림 알림(`alertIfBacklogged`)의 기존 모양

## 검증 대상

- F02-SCN-016, F02-SCN-017, F02-SCN-019, F02-SCN-020, F02-SCN-022, F02-SCN-025, F02-SCN-032, F02-SCN-033 — 확인 방법은 `verification.md`의 같은 ID. F02-SCN-019·020의 운영자 기록 뒤는 #438이 본다
- P-SCN-003 중 통합 테스트가 '조회로 정하기' 표의 대표 줄을 본다 (P-FR-004)
- P-SCN-005 환불 배치가 인증 실패를 받으면 그 차례의 나머지를 부르지 않고 알리며, 이어지면 1시간마다 다시 알리고 고치면 다음 차례에 새 키로 완료된다 (P-FR-004, P-FR-006, P-FR-009). 1시간 넘기기 쪽은 step 4
- P-SCN-006 중 회원 요청 흐름과 발송 배치, 두 서버의 환불 대사(한쪽이 조회 뒤 멈췄다 깨어나는 경우 포함) (P-FR-007)
- P-SCN-011 다시 집는 간격이 10초, 30초, 2분, 5분, 10분, 그 뒤 10분이고 보낸 지 90초가 안 된 환불은 집지 않는다 (P-FR-005)
- P-SCN-013 취소될 수 없다는 답이나 금액이 다른 취소는 1시간을 기다리지 않고 그 차례에 사람이 처리로 넘어간다 (P-FR-004)
- P-SCN-018 같은 토스 멱등 키로 다시 확인할 환불도 먼저 조회하고, 이 환불의 취소가 있으면 다시 보내지 않고 완료한다 (P-FR-004). 집기만 커밋되고 토스를 부르지 않은 채 멈춘 `IN_PROGRESS`가 90초 뒤 같은 키로 다시 나가 완료되는 경우도 본다
- P-SCN-019 받아들이지 않음 결제 시도의 환불은 승인 흐름에서 토스를 부르지 않고 열린 지 10초 뒤 발송 배치가 보낸다 (P-FR-007)
- P-SCN-023 중 통합 테스트: 고른 뒤 시계를 55분 너머로 옮기면 집지 않고, 환불 대사는 조회만 한다 (P-FR-005)
- P-SCN-025 통합 테스트 쪽 (P-FR-004)
- P-SCN-026 한 차례 대상 수가 밀림 기준을 넘으면 그 배치 이름으로 알리고, 1시간 안에는 다시 알리지 않으며, 알림이 실패해도 그 차례는 끝까지 돈다 (P-FR-011)

## 구현 지시

1. 검증 대상의 시나리오를 먼저 테스트로 옮긴다. 시나리오와 `docs/spec-harness/implementations/F02-v6-payment-refund/verification.md`가 적은 값·경계·확인 방법을 그대로 쓰고, 기존 테스트 구조에 맞춰 둔다.
2. `DispatchRefundUseCase`: 열린 지 10초가 지났고 55분이 안 된 `READY`를 골라 건마다 `SendRefundUseCase`로 같은 키로 보낸다.
3. `ReconcileRefundUseCase`: 간격표가 된 `UNKNOWN`과 보낸 지 90초가 지난 `IN_PROGRESS` 중 열린 지 1시간이 안 된 것을 고른다. 건마다 phase 3 step 1의 `Refund` 대사 집기 메서드로 대사 횟수를 올려 따로 커밋해 집는다. 이 집기에서 `IN_PROGRESS`는 `UNKNOWN`(`NO_ANSWER`)이 된다. 조회한 뒤 `RefundRecheckPolicy`의 출력대로 하고, 그 전이는 집기의 값과 대조한다. 55분이 지났으면 조회만 한다.
4. 낙관 락 충돌은 `RefundService`가 잡지 않고 위로 던진다. 다시 시도는 트랜잭션 밖의 usecase가 서비스를 새로 불러 세 번까지 한다(`docs/conventions/optimistic-lock.md` 3.4). 세 번 다 지면 그 상태로 두고 대사가 맡는다.
5. 대상을 고르는 시간 경계와 다시 알리는 간격은 `RefundPostProcessPolicy`에서 받는다. usecase나 support 클래스가 `Duration`을 직접 들지 않는다.
6. 배치는 건마다 집기와 처리를 격리해, 한 건이 예외로 끝나면 에러 로그를 남기고 다음 건으로 간다. 그 차례의 나머지를 멈추는 것은 인증 실패뿐이다.
7. 두 배치는 취소나 조회가 인증 실패를 받으면 그 차례의 나머지를 부르지 않고 `PgAuthFailureAlert`를 부른다.
8. 두 배치는 한 차례 대상 수와 다시 알릴지를 `RefundPostProcessPolicy`로 판정해 `NotificationPort.notifyReconcileBacklog`로 알린다. 결제의 `PaymentPostProcessPolicy`는 부르지 않는다. 알림이 실패하면 에러 로그를 남기고 차례를 이어 간다.
9. 한 차례에 집는 수는 자르지 않는다. 표가 "에러 로그"라고 한 결과(금액이 다름, `ANSWER_MISMATCH`)는 usecase나 서비스가 로그로 남긴다.
10. 1시간은 테스트가 시각을 정하고 옮기는 시계로 통합 테스트에서 배치를 차례 간격대로 직접 불러 본다. 겹침은 실제 DB를 쓰는 동시성 테스트로 본다.
11. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 이 작업은 "적지 않은 예외는 공통 처리를 따른다"를 승인받지 않았으므로, 설계(`docs/spec-harness/implementations/F02-v6-payment-refund/architecture.md` '오류 코드', `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md`)에 없는 예외는 공통 처리로 두지 말고 `status: blocked`로 끝내 상황을 보고한다. 공통 처리로 둔 것이 생기면 `docs/spec-harness/implementations/F02-v6-payment-refund/common-handling-checks.md`에 `- [ ]` 한 줄로 적는다.

## 주의사항

- 하지 마라: 두 배치를 스케줄러에 붙이는 것. 이유: 스케줄러 구성은 step 4가 맡는다. 이 step은 usecase까지만 만든다.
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
