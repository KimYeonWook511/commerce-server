# Step 4 — hand-over-recheck-and-notify

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

1시간 넘기기와 넘긴 뒤 조회를 만들고, 환불 전용 풀과 1시간 넘기기 전용 스레드에 네 배치를 붙이며, 환불 통지의 대상과 문구를 바꾼다.

## 관련 문서

- `docs/spec-harness/implementations/F02-v6-payment-refund/spec.md` — 이번 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/F02-v6-payment-refund/verification.md` — 시나리오마다 확인하는 방법
- `docs/spec-harness/implementations/F02-v6-payment-refund/upstream/scenarios.md`·`docs/spec-harness/implementations/F02-v6-payment-refund/upstream/contract.md` — 가져온 시나리오와 계약(읽기만)
- `docs/spec-harness/implementations/F02-v6-payment-refund/architecture.md` — '배치'의 1시간 넘기기·넘긴 뒤 조회, '알림'(알림에 싣는 값과 싣지 않는 값의 정본), '동시성 정리', '토스에 동시에 나가는 호출'
- `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md` — '시간 규칙'의 배치 주기, '넘긴 뒤 조회', '이 환불의 결제사 취소'
- `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md` — '근거가 낡았으면 바꾸지 않는다'
- `docs/spec-harness/implementations/F02-v6-payment-refund/adr.md` — ADR-L5·L6·L9
- `PaymentSchedulerConfig` — 스케줄러 풀 구성의 기존 모양

## 검증 대상

- F02-SCN-018 결제사가 답하지 않는 동안 대사를 여러 차례 불러도 진행 중이고 주문 취소·재고가 그대로이며, 1시간이 되면 사람이 처리로 넘어가 다음 통지 차례에 운영자 알림이 나간다. 받아들이지 않음 결제 시도의 환불로도 본다 (F02-FR-008, F02-FR-010). 확인 방법은 `verification.md`의 같은 ID. 운영자 기록은 #438이 본다
- F02-SCN-038 넘긴 뒤 조회가 성립을 찾아 완료로 바꾸고 같은 취소 멱등 키의 취소가 환불 완료를 돌려준다. 대사를 거치지 않은 환불로도 본다
- P-SCN-005 중 인증 실패가 1시간 넘게 이어지면 1시간 넘기기가 그 환불을 넘긴다
- P-SCN-006 중 환불 대사와 1시간 넘기기, 넘기기와 늦게 온 취소 답, 두 서버의 넘긴 뒤 조회 (P-FR-007)
- P-SCN-009 열린 지 1시간이 된 완료가 아닌 환불은 토스를 부르지 않고 사람이 처리로 넘어가고, 다음 통지 차례에 상점관리자 확인 안내가 실린 알림이 간다 (P-FR-001, P-FR-009)
- P-SCN-010 사람이 처리 환불로는 새 취소가 없고, 보낸 적 있는 것만 10분마다 조회해 성립이면 완료와 완료 알림, 완료 알림은 성공할 때까지 다시 나간다 (P-FR-001, P-FR-009)
- P-SCN-012 토스가 답하지 않아 환불 풀이 모두 잡혀도 열린 지 1시간이 된 환불은 1시간 + 한 주기 안에 넘어간다. 실제 스케줄러 구성으로 본다 (P-FR-002, P-FR-009, P-FR-011)
- P-SCN-015 환불 배치가 오래 도는 동안에도 결제 통지·환불 통지·만료가 자기 주기에 돈다 (P-FR-011)
- P-SCN-024 완료를 정할 때 결제사 취소가 둘 이상이면 완료와 이중 취소 표시·모든 거래 키가 남고, 완료 알림이 성공할 때까지 나가며, 사람이 처리를 거쳤으면 두 안내가 함께 실린다 (P-FR-003)

## 구현 지시

1. 검증 대상의 시나리오를 먼저 테스트로 옮긴다. 시나리오와 `docs/spec-harness/implementations/F02-v6-payment-refund/verification.md`가 적은 값·경계·확인 방법을 그대로 쓰고, 기존 테스트 구조에 맞춰 둔다.
2. `HandOverOverdueRefundUseCase`: 열린 지 1시간이 된 `READY`·`IN_PROGRESS`·`UNKNOWN`을 고르고, 토스를 부르지 않고 고를 때 본 값과 대조해 `MANUAL_REVIEW`(`UNSETTLED_TOO_LONG`)로 바꾼다.
3. `RecheckReviewedRefundUseCase`: 토스에 보낸 적 있는 `MANUAL_REVIEW` 중 기준 시각에서 10분이 지난 것을 phase 3 step 1의 `Refund` 넘긴 뒤 조회 집기 메서드로 집어 조회한다. `RefundRecheckPolicy`가 완료라고 하면 집기가 돌려준 근거 값과 기대 상태 `MANUAL_REVIEW`로 `Payment.confirmRefundByPg`를 불러 완료한다. 낙관 락 충돌은 서비스가 위로 던지고, 이 usecase가 트랜잭션 밖에서 서비스를 새로 불러 세 번까지 한다(`docs/conventions/optimistic-lock.md` 3.4). 세 번 다 지면 그 상태로 두고 다음 넘긴 뒤 조회 차례가 다시 집는다.
4. 대상을 고르는 시간 경계와 다시 알리는 간격은 `RefundPostProcessPolicy`에서 받는다. usecase나 support 클래스가 `Duration`을 직접 들지 않는다.
5. 배치는 건마다 집기와 처리를 격리해, 한 건이 예외로 끝나면 에러 로그를 남기고 다음 건으로 간다. 그 차례의 나머지를 멈추는 것은 인증 실패뿐이다.
6. `payment/presentation/scheduler/`에 환불 전용 풀(`refundTaskScheduler`, 2개)과 1시간 넘기기 전용 스레드(`refundHandOverScheduler`)를 둔다. 발송·대사·넘긴 뒤 조회는 풀에서, 1시간 넘기기는 전용 스레드에서 돌고, 네 배치 모두 앞 차례가 끝난 뒤 10초 쉬고 다시 돈다(fixed delay).
7. `NotifyRefundUseCase`의 대상을 `MANUAL_REVIEW`와 완료 알림이 남은 환불로 바꾸고, 보내기 직전에 상태를 다시 읽어 달라졌으면 보내지 않는다. 완료 알림이 남았는지는 phase 3 step 1의 `Refund` 판정 메서드로 본다. 문구는 `docs/spec-harness/implementations/F02-v6-payment-refund/architecture.md` '알림'대로다. 완료 알림은 보내는 데 성공한 뒤 `Refund`의 완료 알림 기록 메서드로 `completionNotifyAt`을 찍는다. 대상을 고르는 순서는 같은 절대로이고, 그 순서를 대상 조회 port 주석에 적는다. 통합 테스트는 순서의 단계마다 앞 단계가 뒤 단계의 정렬 키와 상관없이 앞서는지 데이터를 갈라 본다. 알린 적 있는 `MANUAL_REVIEW` 100건보다 식별자가 큰, 알린 적 없는 `MANUAL_REVIEW`가 그 차례에 나가는지, 그리고 완료 알림이 남은 환불은 마지막으로 알린 시각이 다시 알릴 `MANUAL_REVIEW` 100건보다 최근이어도 그 차례에 나가는지 본다(P-FR-001).
8. `NotificationPort`와 `SlackNotificationAdapter`에 완료 알림 메서드를 더한다. `manual-review` webhook으로 보내고 설정 키는 더하지 않는다. 이 파일들과 `NotifyRefundUseCase`는 고치기 전에 메인이 사용자에게 알린다(`plan.md` '원칙 점검'의 규칙 문서 수정).
9. 겹침은 실제 DB를 쓰는 동시성 테스트로, 스레드 구성은 실제 스케줄러 구성으로 본다.
10. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 이 작업은 "적지 않은 예외는 공통 처리를 따른다"를 승인받지 않았으므로, 설계(`docs/spec-harness/implementations/F02-v6-payment-refund/architecture.md` '오류 코드', `docs/spec-harness/implementations/F02-v6-payment-refund/data-model.md`)에 없는 예외는 공통 처리로 두지 말고 `status: blocked`로 끝내 상황을 보고한다. 공통 처리로 둔 것이 생기면 `docs/spec-harness/implementations/F02-v6-payment-refund/common-handling-checks.md`에 `- [ ]` 한 줄로 적는다.

## 주의사항

- 하지 마라: 알림에 회원 번호·결제 키·시크릿 키·토스 응답 원본을 싣는 것. 이유: `docs/spec-harness/implementations/F02-v6-payment-refund/architecture.md` '알림'이 막는다.
- 하지 마라: 1시간 넘기기가 토스를 부르거나 환불 전용 풀을 함께 쓰게 하는 것. 이유: 토스가 답하지 않아도 1시간 약속을 지켜야 한다(ADR-L6·L9).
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
