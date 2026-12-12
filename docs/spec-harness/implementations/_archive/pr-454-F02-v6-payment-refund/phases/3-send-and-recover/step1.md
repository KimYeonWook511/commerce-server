# Step 1 — refund-transitions-and-policies

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

환불의 전이 메서드, 두 정책(`RefundRecheckPolicy`·`RefundPostProcessPolicy`), `Payment.confirmRefundByPg`를 도메인에 만든다.

## 관련 문서

- `docs/spec-harness/implementations/F02-v6-payment-refund/spec.md` — 이번 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/F02-v6-payment-refund/verification.md` — 시나리오마다 확인하는 방법
- `docs/spec-harness/implementations/F02-v6-payment-refund/upstream/scenarios.md`·`docs/spec-harness/implementations/F02-v6-payment-refund/upstream/contract.md` — 가져온 시나리오와 계약(읽기만)
- `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md` — 'Aggregate', 'Refund 필드', '`reviewCode` 값', '시간 규칙', '상태', '상태 전이', '근거가 낡았으면 바꾸지 않는다', '취소 답', '조회로 정하기', '넘긴 뒤 조회', '이 환불의 결제사 취소', '불변식'
- `docs/spec-harness/implementations/F02-v6-payment-refund/adr.md` — ADR-L5·L6·L8·L10·L11
- `docs/conventions/optimistic-lock.md` 1.4·1.5절
- `Payment.recordReconciled` — 집기를 엔티티 메서드로 하는 선례

## 검증 대상

- P-SCN-003 중 `RefundRecheckPolicy` 단위 테스트 (P-FR-004). 이 정책은 '취소 답'의 갈래 열, '조회로 정하기', '넘긴 뒤 조회' 세 표를 모두 판정하고 단위 테스트가 세 표의 모든 줄을 본다. 판단할 수 없음 줄과 `ANSWER_MISMATCH` 줄은 보류 출력과 그 `pendingAnswer` 값을 본다. 통합 테스트는 step 3
- P-SCN-020 `Payment.confirmRefundByPg`가 남의 환불과 이미 완료된 환불은 반영하지 않고, 반영 뒤 돌려준 금액이 환불 금액 합을 넘으면 금액은 올리지 않되 환불은 `SUCCEEDED`이며, 성립 전이를 `Payment` 밖에서 부르지 못한다 (F02-FR-011). 이 step은 "에러 로그 대상"이라는 결과 값까지 보고, 로그는 step 2가 본다
- P-SCN-021 `RefundPostProcessPolicy`의 시간·밀림 경계 (P-FR-005, P-FR-006, P-FR-009)
- P-SCN-023 중 `Refund` 단위 테스트가 집기 전이의 55분 경계 시각을 본다 (P-FR-005). 통합 테스트는 step 3
- P-SCN-009 중 `Refund` 단위 테스트가 넘기는 전이의 1시간 경계 시각을 본다 (P-FR-001, P-FR-009). 통합 테스트는 step 4
- P-SCN-025 중 정책 단위 테스트: 토스가 처리했다고 답했거나 답을 받지 못한 환불은 조회에서 이 환불의 취소가 안 보이고 잔액이 모자라도 `REFUNDABLE_AMOUNT_EXCEEDED`로 넘기지 않는다 (P-FR-004)

## 구현 지시

1. 검증 대상의 시나리오를 먼저 테스트로 옮긴다. 시나리오와 `docs/spec-harness/implementations/F02-v6-payment-refund/verification.md`가 적은 값·경계·확인 방법을 그대로 쓰고, 기존 테스트 구조에 맞춰 둔다.
2. `Refund`에 시도 번호·보류한 답(`pendingAnswer`)·마지막 요청 시각·완료 알림 시각·이중 취소 표시를 매핑하고, `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md` '상태 전이'의 전이마다 메서드를 둔다. 집기 메서드는 커밋할 상태·시도 번호·대사 횟수·`lastRequestedAt`을 근거 값으로 돌려준다. 뒤의 전이(답 반영, 대사·넘긴 뒤 조회의 다음 전이, 넘기기)는 근거 값·기대 상태·지금 시각을 받아 대조한다(`docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md` '근거가 낡았으면 바꾸지 않는다'). `Refund`가 찍는 시각(`lastRequestedAt`·`lastReconcileAt` 등)은 DB 컬럼(`datetime(6)`)과 같은 마이크로초로 잘라 찍는다. 나노초 자리가 있는 시계로 근거 대조가 통과하는지 단위 테스트로 본다.
3. 상태 전이 표 밖의 행 변경도 `Refund`의 이름 있는 메서드로 둔다. 집을 때 본 값을 받는 대사 집기(대사 횟수를 올리고, 보낸 지 90초가 지난 `IN_PROGRESS`는 `UNKNOWN`(`NO_ANSWER`)으로 바꾼다), 넘긴 뒤 조회 집기, `ANSWER_MISMATCH` 보류, 완료 알림 기록(`SUCCEEDED`일 때만)이다. 완료 알림이 필요한지 가르는 판정 메서드도 둔다.
4. `RefundReviewCode`에서 `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md` '`reviewCode` 값'에 없는 옛 값(`REQUEST_REJECTED` 등)을 지운다. 새 값은 phase 2 step 1이 더했다. `reviewCode`는 `MANUAL_REVIEW`로 갈 때만 채우고 `SUCCEEDED`가 돼도 지우지 않는다.
5. `RefundRecheckPolicy`(`payment/domain/policy`)는 지금 상태(`MANUAL_REVIEW` 포함), `pendingAnswer`, 취소 답의 뜻이나 조회 결과, 55분이 지났는지를 받아 완료·사람이 처리(까닭)·보류(`pendingAnswer`)·같은 키로 다시·새 키로 다시·그대로 둠을 낸다. 보류는 '취소 답'의 판단할 수 없음 줄과 '조회로 정하기'의 `ANSWER_MISMATCH` 줄이 내고, 서비스는 이 출력을 `Refund`의 이름 있는 메서드(`UNKNOWN` 전이, `ANSWER_MISMATCH` 보류)로만 반영한다. 표마다 위에서부터 처음 맞는 줄이다. 표가 "에러 로그"라고 한 줄은 그 사실도 출력에 싣는다.
6. `RefundPostProcessPolicy`가 발송 틈 10초, 보낸 뒤 유예 90초, 간격표, 55분, 1시간, 넘긴 뒤 조회 10분(기준 시각이 없으면 마지막으로 보낸 때), 인증 실패 재알림 1시간, 밀림 기준과 밀림 재알림 1시간을 판정한다. 밀림 기준은 `payment.postprocess.reconcile.backlog-threshold`를 `application/config/`가 읽어 넘긴다.
7. `Payment.confirmRefundByPg(refund, 결제사 취소 목록, 근거)`가 유일한 성립 관문이다. `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md` 'Aggregate'대로 `cancelReason` 문자열 없이 `PgRefundCancel`의 값으로 환불 키·`DONE`·금액·`transactionKey`를 대조하고, 근거 값·기대 상태를 지금 행과 대조한다. 항목이 둘 이상이면 이중 취소 표시와 모든 거래 키를 남긴다. 결제 행의 돌려준 금액은 환불 하나당 한 번만 올린다. 금액을 올리지 않은 경우와 이중 취소는 결과 값으로 돌려준다.
8. `Refund.confirmPgCancel`을 `Payment` 밖에서 부르지 못하게 ArchUnit 규칙을 `ArchitectureRulesTest`에 더한다.
9. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 이 작업은 "적지 않은 예외는 공통 처리를 따른다"를 승인받지 않았으므로, 설계(`docs/spec-harness/implementations/F02-v6-payment-refund/architecture.md` '오류 코드', `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md`)에 없는 예외는 공통 처리로 두지 말고 `status: blocked`로 끝내 상황을 보고한다. 공통 처리로 둔 것이 생기면 `docs/spec-harness/implementations/F02-v6-payment-refund/common-handling-checks.md`에 `- [ ]` 한 줄로 적는다.

## 주의사항

- 하지 마라: 실패로 끝나는 환불 상태나 `SUCCEEDED`에서 나가는 전이를 만드는 것. 이유: 완료는 다시 바뀌지 않고 실패 종착이 없다(F02-FR-008·009, ADR-L5).
- 하지 마라: `payment/domain`·`order/domain`에 로그를 남기는 것. 이유: `docs/conventions/logging.md`가 도메인 로그를 막는다. 도메인은 에러 로그 대상인 결과를 값으로 돌려주고, 받은 서비스나 usecase가 남긴다.
- 하지 마라: `docs/spec-harness/implementations/F02-v6-payment-refund/upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드·테스트 이름·주석에 `F02-SCN-…`·`P-SCN-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: spec은 작업 뒤 `_archive`로 옮겨져 ID가 뜻을 잃는다(`CLAUDE.md` 핵심 규칙 4). 근거가 필요하면 문장으로 적는다.
- 하지 마라: `GlobalExceptionHandler`·`CommonErrorCode`와 회원(member) 도메인을 고치는 것. 이유: 설계가 바꾸지 않기로 했고 이번 범위 밖이다.
- 하지 마라: spec 문서와 지금 코드가 어긋날 때 한쪽을 골라 메우는 것. 이유: 결제·환불은 위험영역이라 가정으로 메우지 않는다. `status: blocked`로 끝내고 어긋난 곳을 보고한다.

## Acceptance Criteria

```bash
./gradlew test
```
