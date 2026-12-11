# Plan: F01-v5-payment-sync

> 이 문서는 이 spec의 총괄 설계서다. "무엇을·왜"(spec.md)를 받아 "어떻게 만들 것인가"를 정한다.
> 요구와 `불변` 시나리오는 이 plan이 확정되어 Design이 닫힐 때 동결된다.

- 상태: Approved

---

## Summary

- F01-v5는 기능 spec에서 시간 약속과 결제사 답의 분류를 빼 약속을 줄였고, 확인 중인 결제가 승인 요청 시각부터 1시간 안에 확정되지 않으면 운영자에게 알리게 했다. 지금 코드가 대부분 지키므로 운영 코드는 통지 대상의 순서만 고친다(`spec.md` Clarifications).
- 결제 통지 배치가 확인 중인 상태마다 알리는지, 쌓인 시도가 한 주기에 집는 수를 넘어도 알린 적 없는 시도를 먼저 알리는지 확인하는 테스트를 더한다. 지금 테스트는 `UNKNOWN`인 시도만 본다.

## 기술 맥락

- **스택**: 이 저장소의 규칙 문서를 따른다.
- **새 의존성**: 없음
- **성능·제약**: 해당 없음
- **규모·범위**: 해당 없음
- **미해결 기술 선택**: 없음

## 원칙 점검

- **위험영역 점검**: 결제·상태 전이에 닿지만 전이는 바꾸지 않는다. `spec.md`에 미확정 마커가 없다.
- **참조 규약 위반 여부**: 없다. 결제사 답의 분류 규칙은 `PgLookupVerdict`·`TossResponseClassifier`에 그대로 두고, 근거를 `adr.md`에 남겨 Root Sync에서 `docs/conventions/exception.md` '결제 결과 UNKNOWN'에 반영한다.
- **트랜잭션 경계**: 바꾸지 않는다.
- **시나리오 충족 점검**: `verification.md`의 모든 시나리오를 기존 테스트, 이번에 더하는 테스트, PR#446의 Slack 어댑터 테스트, 다른 플랫폼이 확인한다. 테스트 이름은 `verification.md`에 있다.

## 구조 결정

- 구조·데이터 모델·API를 바꾸지 않는다.
- 알림 대상 조건과 기준 시각은 `NotifyPaymentUseCase`와 `PaymentRepository.findNotifyTargets`(상태 `IN_PROGRESS`·`UNKNOWN`, 승인 요청 시각이 `payment.postprocess.notify.escalation`(1시간)보다 앞)가 정한 그대로다. 이 두 상태는 계약의 `PENDING`으로 보이는 상태(`PaymentStatus.isPending()`) 전부와 같다.
- 1시간은 확정 기한이 아니라 운영자에게 알리는 기준이다. 확인 중인 시도를 시간만으로 끝내지 않는다. 1시간을 확정 기한으로 적은 곳은 `_archive`를 뺀 코드 주석과 루트 문서 전부를 이 뜻으로 고친다. 지금은 `PaymentPostProcessPolicy.requestedBeforeForNotify` 주석(실행에서), `docs/api-spec.md`의 `PENDING` 설명과 `docs/db-schema.md`의 `approval_requested_at` 설명(Root Sync에서)이다. 머지된 루트 ADR은 본문을 고치지 않고 새 ADR로 대체한다. 근거에 1시간 안 확정 약속을 적은 `docs/adr/20261203-pr437-reconcile-timestamps-from-approval-request.md`는 `adr.md` ADR-L5가 대체한다.
- 대상을 집는 순서만 바꾼다. `findNotifyTargets`의 정렬을 결제 식별자 순(`p.id`)에서 알린 적 없는 시도 먼저, 그다음 마지막으로 알린 시각(`lastNotifyAt`)이 이른 순, 같으면 `p.id` 순으로 바꾸고, 같은 순서를 `PaymentRepository.findNotifyTargets` 주석에 적는다. 한 주기에 집는 수(`BATCH_SIZE` 100)는 그대로다. 결정과 대안은 `adr.md` ADR-L4다.
- 알림은 `NotificationPort`의 구현(`SlackNotificationAdapter`, PR#446)이 Slack으로 보내고, 전송에 실패하면 예외를 던져 통지 시각을 남기지 않는다. 이 작업은 알림 통로와 실패 처리를 바꾸지 않는다.
- 기능 spec에서 빠진 결제사 답 분류 중 "그런 결제 없음"의 10분 규칙은 근거를 적은 곳이 기능 spec뿐이었는데 거기서 빠져, 그 규칙과 가정·위험을 `adr.md` ADR-L1로 남긴다. 다시 확인한 답으로 "더는 승인될 수 없다"고 보는 기준은 ADR-L2, 거절 사유를 어느 답에서 가져오는지는 ADR-L3으로 남긴다. 승인 답을 나누는 규칙은 루트 ADR `20261203-pr437-toss-approval-three-outcomes.md`이 이미 근거를 적었다.

## 설계 문서 구성 (이 spec에서 작성할 하위 문서)

- [ ] `architecture.md`
- [ ] `data-model.md`
- [ ] `db-schema.md`
- [ ] `api-spec.md`
- [x] `adr.md` — 기능 spec이 서버에 맡긴 판정 셋: "그런 결제 없음"의 10분 규칙(L1), 더는 승인될 수 없다고 보는 기준(L2), 거절 사유를 가져오는 답(L3). 결제 통지 대상의 순서(L4), 1시간 안 확정 약속을 근거로 든 루트 ADR의 대체(L5)
- [ ] `research.md`

## Phase 구성 *(필수)*

통합 지점이 한 번이라 나누지 않는다.

- **`1-main`**: 결제 통지 배치가 `isPending()`인 상태마다 승인 요청 시각부터 1시간이 넘으면 알리고, 1시간이 안 됐거나 그 밖의 상태면 알리지 않는다. 대상이 한 주기에 집는 수를 넘으면 알린 적 없는 시도를 먼저 알린다(P-SCN-025). CI와 같은 테스트 네 묶음이 통과한다.

## 복잡도·예외 기록

해당 없음
