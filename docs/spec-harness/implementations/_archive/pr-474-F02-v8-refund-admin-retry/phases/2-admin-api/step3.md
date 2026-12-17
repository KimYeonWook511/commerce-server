# Step 3 — retry-refund-contention

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

운영자 환불이 다른 운영자 환불·알림 배치·늦게 온 자동 답과 겹쳐도 토스 취소가 많아야 하나이고, 자기 집기에 막히지 않게 경합에 진 뒤의 처리를 더하고 실제 DB의 동시성 테스트로 확인한다.

## 관련 문서

> 구현 전에 **읽을** 문서. 확인할 대상은 아래 `## 검증 대상`에 적는다.

- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/spec.md` — 이번 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/verification.md` — 시나리오마다 확인하는 방법
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/scenarios.md`·`docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/contract.md` — 가져온 시나리오와 계약(읽기만)
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/architecture.md` — '운영자 환불의 흐름'의 경합 줄
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/data-model.md` — '운영자 환불의 전이'
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/adr.md` — ADR-L3
- `docs/conventions/optimistic-lock.md` — '결제사를 부르기 직전의 전이', '결제사 응답을 반영하는 전이'
- `docs/conventions/testing.md` — 동시성 테스트

## 검증 대상

- F02-SCN-041 한 환불에 운영자 환불을 여러 번 또는 동시에 요청해도 토스 취소는 많아야 하나이고 모든 요청이 200을 받는다. 처리 중에 온 요청은 `PENDING`과 마지막 이유를 받는다. 이미 완료된 환불은 `SUCCEEDED`이고 토스를 부르지 않는다 (F02-FR-011, F02-FR-016, F02-SC-008)
- P-SCN-007 집거나 보내기 직전 확인을 커밋한 뒤 1분 안에는 다른 운영자 환불이 집지 못하고 1분 뒤에는 집는다. 늦게 깨어난 앞 요청은 보내기 직전 확인에서 물러난다. 확인 뒤 늦게 옛 키로 보내도 다른 요청은 90초 안에 새 키로 보내지 않는다 (P-FR-005)
- P-SCN-008 운영자 환불과 늦게 온 자동 취소 답이 겹쳐도 옛 근거로 상태를 바꾸지 않고 토스 취소는 많아야 하나다 (P-FR-005, F02-FR-011)
- P-SCN-013 집기가 알린 시각 기록과 겹쳐 지면 다시 집어 토스를 조회하고, 보내기 직전 확인이 겹쳐 지면 그 확인을 다시 해 토스에 보낸다. 지난 이유를 그대로 돌려주지 않고 자기 집기에 막혀 처리 중으로 답하지 않는다 (P-FR-005)

## 구현 지시

1. 검증 대상의 시나리오를 먼저 테스트로 옮긴다. 시나리오와 `docs/spec-harness/implementations/F02-v8-refund-admin-retry/verification.md`가 적은 값·경계·확인 방법을 그대로 쓰고, 기존 테스트 구조에 맞춰 둔다.
2. 집기와 보내기 직전 확인이 운영자 환불이 아닌 쓰기와의 낙관 락 경합에 지면 `ContentionRetry`로 그 전이를 다시 한다. 집기는 `claimRetry`를 그대로 다시 하고, 보내기 직전 확인은 집기가 돌려준 근거로 `prepareRetrySend`를 다시 한다. 끝내 지면 자기 집기를 놓고 지금 상태를 돌려준다(`docs/spec-harness/implementations/F02-v8-refund-admin-retry/architecture.md` '운영자 환불의 흐름'의 경합 줄).
3. 조회·취소 답의 반영이 경합에 지면 `ContentionRetry`로 다시 하고, 끝내 지면 반영하지 않고 자기 집기를 놓을 수 있으면 놓은 뒤 200으로 지금 상태를 돌려준다.
4. 동시 요청과 겹침은 실제 DB를 쓰는 동시성 테스트로 본다. 겹치는 쌍은 테스트용 결제사의 붙잡기 장치나 테스트용 시계로 두 흐름이 실제로 겹친 상태를 만든다. 알린 시각 기록과의 경합은 그 전이의 커밋 직전에 알림 쓰기를 끼워 넣어 만든다.
5. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 이 작업은 환불, 곧 돈이 오가는 흐름이라 설계(`docs/spec-harness/implementations/F02-v8-refund-admin-retry/architecture.md`, `docs/spec-harness/implementations/F02-v8-refund-admin-retry/data-model.md`)에 없는 예외를 찾으면 공통 처리로 두지 말고 `status: blocked`로 끝내 상황을 보고한다. `docs/spec-harness/implementations/F02-v8-refund-admin-retry/spec.md` Clarifications의 '운영자 환불 중 계약에 없는 예외'는 실행 중 예상하지 못한 오류를 따로 잡지 않고 `GlobalExceptionHandler`에 맡긴다는 뜻이고, 구현 중 찾은 예외를 묻지 않고 공통 처리로 둬도 된다는 허락이 아니다. blocked로 보고한 뒤 사용자가 공통 처리로 두라고 한 예외는 `docs/spec-harness/implementations/F02-v8-refund-admin-retry/common-handling-checks.md`에 `- [ ]` 한 줄로 적는다.

## 주의사항

- 하지 마라: 토스 호출을 트랜잭션 안에서 하는 것. 이유: `docs/spec-harness/implementations/F02-v8-refund-admin-retry/plan.md` '원칙 점검'의 트랜잭션 경계.
- 하지 마라: `@Transactional` 메서드 안에서 낙관 락 충돌을 잡아 다시 시도하는 것. 이유: 첫 충돌로 트랜잭션이 롤백만 할 수 있는 상태가 돼 다시 시도가 모두 실패한다(`docs/conventions/optimistic-lock.md`).
- 하지 마라: `payment/domain`에 로그를 남기는 것. 이유: `docs/conventions/logging.md`가 도메인 로그를 막는다.
- 하지 마라: `docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드·테스트 이름·주석에 `F02-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: spec은 작업 뒤 `_archive`로 옮겨져 ID가 뜻을 잃는다(`CLAUDE.md` 핵심 규칙 4). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 실제 토스 API나 실제 Slack webhook을 부르는 것, `.env*`의 값을 읽어 로그·출력에 내는 것. 이유: 실제 결제사·Slack 호출은 사용자에게 먼저 물어야 하고, 비밀 값은 화면·로그에 내지 않는다.
- 하지 마라: spec 문서와 지금 코드가 어긋날 때 한쪽을 골라 메우는 것. 이유: 결제·환불은 위험영역이라 가정으로 메우지 않는다. `status: blocked`로 끝내고 어긋난 곳을 보고한다.
- 하지 마라: 경합을 비관 락이나 애플리케이션 메모리 잠금으로 막는 것. 이유: 설계는 환불 행의 운영자 환불 시작 시각과 낙관 락으로 막기로 했고(`adr.md` ADR-L3), 서버가 여러 대여도 같아야 한다.
- 하지 마라: 경합 시나리오를 대역 저장소의 단위 테스트만으로 통과시키는 것. 이유: 실제 트랜잭션·잠금 거동을 재현하지 못한다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew batchTest
./gradlew concurrencyTest
```
