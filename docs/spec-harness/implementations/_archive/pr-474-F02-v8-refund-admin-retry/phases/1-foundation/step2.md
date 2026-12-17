# Step 2 — remove-recheck-after-hand-over

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

운영자 환불 대상으로 넘긴 환불을 서버가 10분마다 토스에 조회하던 배치와 그에 딸린 대상 조회·집기·반영·시간 규칙을 지운다. 넘어간 환불은 어떤 배치도 집지 않는다.

## 관련 문서

> 구현 전에 **읽을** 문서. 확인할 대상은 아래 `## 검증 대상`에 적는다.

- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/spec.md` — 이번 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/verification.md` — 시나리오마다 확인하는 방법
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/scenarios.md`·`docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/contract.md` — 가져온 시나리오와 계약(읽기만)
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/architecture.md` — '지우는 것'
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/adr.md` — ADR-L2, ADR-L7
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/verification.md` — '없어진 시나리오' 표(지우거나 고칠 테스트)

## 검증 대상

- P-SCN-001 운영자 환불 대상으로 넘어간 환불은 발송 배치·환불 대사·1시간 넘기기 어느 것도 집지 않고, 토스 조회와 취소가 나가지 않는다. 넘긴 뒤 조회 배치가 없다 (P-FR-001)
- F02-SCN-016 중 1시간 안에 완료되지 않아 넘어간 뒤에는 배치가 토스를 부르지 않는다 (F02-FR-008)
- 기존 환불 배치(발송·대사·1시간 넘기기·알림)의 스케줄 구성과 동작 유지

## 구현 지시

1. 검증 대상의 시나리오를 먼저 테스트로 옮긴다. 시나리오와 `docs/spec-harness/implementations/F02-v8-refund-admin-retry/verification.md`가 적은 값·경계·확인 방법을 그대로 쓰고, 기존 테스트 구조에 맞춰 둔다.
2. `docs/spec-harness/implementations/F02-v8-refund-admin-retry/architecture.md` '지우는 것'에 적힌 클래스·메서드·쿼리·시간 규칙과 `RefundRecheckPolicy.decideOnLookup`의 `MANUAL_REVIEW` 갈래를 지운다.
3. `docs/spec-harness/implementations/F02-v8-refund-admin-retry/verification.md` '없어진 시나리오' 표의 테스트를 표대로 지우거나 고친다. 스케줄러 테스트는 넘긴 뒤 조회 배치를 뺀 구성으로 고친다.
4. 설정 파일에 넘긴 뒤 조회 배치의 스케줄 값이 있으면 함께 지운다.
5. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 이 작업은 환불, 곧 돈이 오가는 흐름이라 설계(`docs/spec-harness/implementations/F02-v8-refund-admin-retry/architecture.md`, `docs/spec-harness/implementations/F02-v8-refund-admin-retry/data-model.md`)에 없는 예외를 찾으면 공통 처리로 두지 말고 `status: blocked`로 끝내 상황을 보고한다. `docs/spec-harness/implementations/F02-v8-refund-admin-retry/spec.md` Clarifications의 '운영자 환불 중 계약에 없는 예외'는 실행 중 예상하지 못한 오류를 따로 잡지 않고 `GlobalExceptionHandler`에 맡긴다는 뜻이고, 구현 중 찾은 예외를 묻지 않고 공통 처리로 둬도 된다는 허락이 아니다. blocked로 보고한 뒤 사용자가 공통 처리로 두라고 한 예외는 `docs/spec-harness/implementations/F02-v8-refund-admin-retry/common-handling-checks.md`에 `- [ ]` 한 줄로 적는다.

## 주의사항

- 하지 마라: 토스 호출을 트랜잭션 안에서 하는 것. 이유: `docs/spec-harness/implementations/F02-v8-refund-admin-retry/plan.md` '원칙 점검'의 트랜잭션 경계.
- 하지 마라: `@Transactional` 메서드 안에서 낙관 락 충돌을 잡아 다시 시도하는 것. 이유: 첫 충돌로 트랜잭션이 롤백만 할 수 있는 상태가 돼 다시 시도가 모두 실패한다(`docs/conventions/optimistic-lock.md`).
- 하지 마라: `payment/domain`에 로그를 남기는 것. 이유: `docs/conventions/logging.md`가 도메인 로그를 막는다.
- 하지 마라: `docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드·테스트 이름·주석에 `F02-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: spec은 작업 뒤 `_archive`로 옮겨져 ID가 뜻을 잃는다(`CLAUDE.md` 핵심 규칙 4). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 실제 토스 API나 실제 Slack webhook을 부르는 것, `.env*`의 값을 읽어 로그·출력에 내는 것. 이유: 실제 결제사·Slack 호출은 사용자에게 먼저 물어야 하고, 비밀 값은 화면·로그에 내지 않는다.
- 하지 마라: spec 문서와 지금 코드가 어긋날 때 한쪽을 골라 메우는 것. 이유: 결제·환불은 위험영역이라 가정으로 메우지 않는다. `status: blocked`로 끝내고 어긋난 곳을 보고한다.
- 하지 마라: 발송 배치·환불 대사·1시간 넘기기의 간격이나 읽기 제한 시간을 바꾸는 것. 이유: 이번 범위 밖이고, 환불 간격은 바꾸지 않기로 했다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew batchTest
./gradlew concurrencyTest
# expect: 1
test -f src/main/java/com/commerce/payment/application/usecase/RecheckReviewedRefundUseCase.java
```
