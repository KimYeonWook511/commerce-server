# Step 4 — hand-over-notice-wording

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

운영자 환불 대상 알림을 관리자 화면에서 운영자 환불하라는 안내로 바꾸고 이유와 환불 거절 사유를 싣는다. 넘긴 뒤 완료된 환불의 완료 알림을 없애고, 토스에서 두 번 취소된 환불의 완료 알림만 남긴다.

## 관련 문서

> 구현 전에 **읽을** 문서. 확인할 대상은 아래 `## 검증 대상`에 적는다.

- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/spec.md` — 이번 범위, 플랫폼 요구, Clarifications
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/verification.md` — 시나리오마다 확인하는 방법
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/scenarios.md`·`docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/contract.md` — 가져온 시나리오와 계약(읽기만)
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/architecture.md` — '알림'
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/data-model.md` — '완료 알림'
- `docs/spec-harness/implementations/F02-v8-refund-admin-retry/adr.md` — ADR-L1 결정 내용의 알림 줄

## 검증 대상

- P-SCN-009 운영자 환불 대상 알림에 운영자 환불 안내, 환불 번호, 이유, 환불 거절 사유가 실리고 직접 돌려주라는 안내와 상점관리자를 먼저 확인하라는 안내는 없다. 넘긴 뒤 완료된 환불에는 완료 알림이 가지 않는다. 토스에서 두 번 취소된 채 완료된 환불에는 돌려받으라는 완료 알림이 간다 (P-FR-006)
- F02-SCN-018 중 1시간이 지나 넘어간 환불이 운영자에게 알려진다 (F02-FR-008)
- F02-SCN-019 중 거절로 넘어간 환불에 알림이 간다 (F02-FR-008)
- 다시 알리는 간격(1시간) 유지

## 구현 지시

1. 검증 대상의 시나리오를 먼저 테스트로 옮긴다. 시나리오와 `docs/spec-harness/implementations/F02-v8-refund-admin-retry/verification.md`가 적은 값·경계·확인 방법을 그대로 쓰고, 기존 테스트 구조에 맞춰 둔다.
2. `NotifyRefundUseCase`의 운영자 환불 대상 알림 문구와 싣는 값을 `docs/spec-harness/implementations/F02-v8-refund-admin-retry/architecture.md` '알림'대로 바꾼다. 이유와 환불 거절 사유는 `Refund`의 값을 쓴다.
3. `NotificationPort.notifyRefundCompleted`에서 까닭을 빼고, `needsCompletionNotice`가 두 번 취소된 환불만 고르게 한다.
4. `SlackNotificationAdapter`의 문구를 같은 뜻으로 맞추고, 그 테스트는 webhook을 부르지 않는 기존 방식으로 본다.
5. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 '공통 처리를 먼저 고른다'를 따른다. 이 step은 돈이 오가지 않으므로, 설계(`docs/spec-harness/implementations/F02-v8-refund-admin-retry/architecture.md`, `docs/spec-harness/implementations/F02-v8-refund-admin-retry/data-model.md`)에 없는 예외가 위험영역에 닿지 않고 기능 spec·계약과 부딪히지 않으며 돈·데이터·권한에 피해를 남기지 않으면 공통 처리로 두고 `docs/spec-harness/implementations/F02-v8-refund-admin-retry/common-handling-checks.md`에 `- [ ]` 한 줄로 상황과 피해가 없다고 본 이유를 적는다. 그 밖의 예외는 `status: blocked`로 끝내 상황을 보고한다.

## 주의사항

- 하지 마라: 토스 호출을 트랜잭션 안에서 하는 것. 이유: `docs/spec-harness/implementations/F02-v8-refund-admin-retry/plan.md` '원칙 점검'의 트랜잭션 경계.
- 하지 마라: `@Transactional` 메서드 안에서 낙관 락 충돌을 잡아 다시 시도하는 것. 이유: 첫 충돌로 트랜잭션이 롤백만 할 수 있는 상태가 돼 다시 시도가 모두 실패한다(`docs/conventions/optimistic-lock.md`).
- 하지 마라: `payment/domain`에 로그를 남기는 것. 이유: `docs/conventions/logging.md`가 도메인 로그를 막는다.
- 하지 마라: `docs/spec-harness/implementations/F02-v8-refund-admin-retry/upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.
- 하지 마라: 코드·테스트 이름·주석에 `F02-SCN-…`·`P-SCN-…`·`P-FR-…`·`ADR-L…` 같은 spec ID를 남기는 것. 이유: spec은 작업 뒤 `_archive`로 옮겨져 ID가 뜻을 잃는다(`CLAUDE.md` 핵심 규칙 4). 근거가 필요하면 문장으로 적는다.
- 하지 마라: 실제 토스 API나 실제 Slack webhook을 부르는 것, `.env*`의 값을 읽어 로그·출력에 내는 것. 이유: 실제 결제사·Slack 호출은 사용자에게 먼저 물어야 하고, 비밀 값은 화면·로그에 내지 않는다.
- 하지 마라: spec 문서와 지금 코드가 어긋날 때 한쪽을 골라 메우는 것. 이유: 결제·환불은 위험영역이라 가정으로 메우지 않는다. `status: blocked`로 끝내고 어긋난 곳을 보고한다.
- 하지 마라: 알림에 회원 번호·구매자 이름·이메일·결제 키·시크릿 키·토스 응답 원본을 싣는 것. 이유: 기존 알림 규칙과 계약이 구매자 정보를 싣지 않는다.
- 하지 마라: 바뀐 문구로 실제 Slack에 보내 보는 것. 이유: 실제 Slack 호출은 사용자에게 먼저 물어야 한다. 필요하면 `status: blocked`로 끝내고 요청한다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew batchTest
./gradlew concurrencyTest
```
