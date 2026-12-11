# Step 1 — notify-never-notified-first

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

결제 통지가 확인 중인 상태(`PaymentStatus.isPending()`)마다 승인 요청 시각부터 1시간이 넘은 시도를 알리고, 대상이 한 주기에 집는 수를 넘어도 알린 적 없는 시도를 먼저 알린다. 1시간을 확정 기한으로 적은 도메인 정책 주석을 알림 기준으로 고친다.

## 관련 문서

- `docs/spec-harness/implementations/F01-v5-payment-sync/plan.md` — '구조 결정', 'Phase 구성'
- `docs/spec-harness/implementations/F01-v5-payment-sync/adr.md` — ADR-L4
- `docs/spec-harness/implementations/F01-v5-payment-sync/verification.md` — F01-SCN-025 행, '플랫폼 시나리오'의 P-SCN-025
- `docs/spec-harness/implementations/F01-v5-payment-sync/spec.md` — Clarifications의 서버 코드·통지 순서 문답
- `docs/spec-harness/implementations/F01-v5-payment-sync/upstream/spec.md` — F01-FR-008
- 코드: `src/main/java/com/commerce/payment/application/usecase/NotifyPaymentUseCase.java`, `src/main/java/com/commerce/payment/domain/repository/PaymentRepository.java`, `src/main/java/com/commerce/payment/infrastructure/persistence/JpaPaymentRepository.java`, `src/main/java/com/commerce/payment/infrastructure/persistence/PaymentRepositoryAdapter.java`, `src/main/java/com/commerce/payment/domain/policy/PaymentPostProcessPolicy.java`, `src/test/java/com/commerce/payment/application/usecase/NotifyPaymentUseCaseIntegrationTest.java`, `src/test/java/com/commerce/payment/infrastructure/persistence/PaymentRepositoryAdapterIntegrationTest.java`

## 검증 대상

- F01-SCN-025 확인 중으로 남은 결제가 승인 요청 시각부터 1시간 안에 확정되지 않으면 운영자에게 알려진다. 서버 쪽은 `isPending()`인 상태(`IN_PROGRESS`·`UNKNOWN`)마다 1시간이 넘은 시도를 알리고, 1시간이 안 됐거나 그 밖의 상태(`READY`·`SUCCEEDED`·`FAILED`·`REJECTED`·`EXPIRED`)인 시도는 알리지 않는 것까지 (F01-FR-008, F01-SC-002)
- P-SCN-025 승인 요청 시각부터 1시간이 넘은 확인 중 시도가 한 주기에 집는 수보다 많아도, 알린 적 없는 시도가 알린 적 있는 시도보다 먼저 알려지고, 알린 적 있는 시도끼리는 마지막으로 알린 시각이 이른 것이 먼저다(같으면 결제 식별자 순) (F01-FR-008, F01-SCN-025)

## 구현 지시

1. 먼저 위 두 시나리오를 테스트로 옮긴다. 시나리오가 적은 값(1시간, 한 주기 100건)과 경계를 그대로 쓴다. 승인 요청 시각이 정확히 1시간 전인 시도는 기존 경계 테스트처럼 알리지 않는 쪽이다. 한 주기를 돌려 무엇이 알려지는지는 통지 usecase 통합 테스트 쪽에, 대상 조회가 돌려주는 순서는 `docs/conventions/testing.md`의 레이어별 전략대로 persistence adapter 테스트 쪽에 두고, 각각 기존 테스트의 시계 대역과 데이터 준비 방식을 따른다.
   - F01-SCN-025: `isPending()`인 상태마다 승인 요청 시각이 1시간을 넘긴 시도가 알려지고, `isPending()`이 아닌 상태마다 같은 시각의 시도가 알려지지 않는다. 상태 목록은 `PaymentStatus` 값에서 `isPending()`으로 갈라, 상태가 더해져도 목록을 손으로 고치지 않게 한다. 시도는 도메인 전이로 만든다. 승인 요청을 거치는 상태(`IN_PROGRESS`·`UNKNOWN`·`SUCCEEDED`·`FAILED`·`REJECTED`)는 승인 요청 시각을 1시간 넘게 지난 값으로 찍는 경로로 만든다. `READY`·`EXPIRED`는 전이상 승인 요청 시각을 가질 수 없으므로 시각 없이 만든다. 모든 상태의 만드는 법을 빠짐없이 정하게 해(예: `default` 없는 `switch` 식) 새 상태가 생기면 컴파일에서 드러나게 한다.
   - P-SCN-025: 결제 식별자 순으로 집으면 결과가 달라지게 데이터를 둔다. 알린 적 없는 시도는 결제 식별자가 가장 크게, 알린 적 있는 시도(알린 지 1시간이 지난 것) 100건은 결제 식별자 순서와 마지막으로 알린 시각 순서가 엇갈리게 둔다. 한 주기를 돌려 알린 적 없는 시도가 알려지는지 본다. 대상 조회(`PaymentRepository.findNotifyTargets`)를 직접 불러 알린 적 있는 시도가 마지막으로 알린 시각이 이른 순(같으면 결제 식별자 순)으로 오는지도 본다.
2. `JpaPaymentRepository.findNotifyTargets`의 정렬을 알린 적 없는 시도(`lastNotifyAt`이 null) 먼저, 그다음 `lastNotifyAt`이 이른 순, 같으면 `p.id` 순으로 바꾼다. null을 먼저 두는 것은 DB의 기본 null 정렬에 기대지 말고 조회문에서 드러나게 쓴다. 대상 조건과 `NotifyPaymentUseCase`의 한 주기에 집는 수는 그대로 둔다.
3. `PaymentRepository.findNotifyTargets` 주석에 이 순서를 대상 조회의 계약으로 적는다. 이유는 한 줄로, 한 주기에 집는 수를 넘게 쌓여도 알린 적 없는 시도가 밀리지 않게 하려는 것이다.
4. `PaymentPostProcessPolicy.requestedBeforeForNotify` 주석의 "결과를 승인 요청부터 이 시간 안에 확정한다는 약속을 어긴 시도"를, 승인 요청부터 이 시간이 지나도록 확인 중인 시도를 운영자에게 알리는 기준이라는 뜻으로 고친다. 확정 기한이라고 읽히는 말을 남기지 않는다.
5. 아래 Acceptance Criteria를 돌려 통과를 확인한다. 통합·배치·동시성 테스트는 Docker가 필요하다.
6. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 "공통 처리를 먼저 고른다"를 따르고, 공통 처리로 둔 것은 `docs/spec-harness/implementations/F01-v5-payment-sync/common-handling-checks.md`에 적는다. 그 밖의 예외는 멈추고 보고한다.

## 주의사항

- 하지 마라: 한 주기에 집는 수(`BATCH_SIZE`)를 바꾸거나 한 주기 안에서 대상이 빌 때까지 되풀이하는 것. 이유: `adr.md` ADR-L4가 택하지 않은 안이다.
- 하지 마라: 대상 조건(상태, 승인 요청 시각, 다시 알리는 간격)을 바꾸는 것. 이유: 알림 대상과 기준 시각은 지금 그대로 F01-FR-008을 지킨다(`spec.md` Clarifications).
- 하지 마라: 1시간이 지난 확인 중 시도를 실패나 다른 상태로 바꾸는 코드를 더하는 것. 이유: 1시간은 알림 기준이고 확인 중인 시도를 시간만으로 끝내지 않는다(`plan.md` 구조 결정).
- 하지 마라: 환불 통지(`NotifyRefundUseCase`)와 그 조회를 고치는 것. 이유: 이 구현 spec의 범위가 아니다.
- 하지 마라: Slack 어댑터와 통지 전송 실패 처리를 고치는 것. 이유: 다른 작업(PR#446)이 맡았고 이 작업은 바꾸지 않는다.
- 하지 마라: 코드 주석·테스트 이름에 spec·ADR 내부 ID(`F01-SCN-025`, `P-SCN-025`, `ADR-L4` 등)를 넣는 것. 이유: `CLAUDE.md` 핵심 규칙 4.
- 하지 마라: 테스트에서 상태 값을 DB 행에 직접 써서 전이로는 만들 수 없는 시도(예: 승인 요청 시각이 있는 `READY`)를 만드는 것. 이유: 일어날 수 없는 데이터로 확인하게 되고, 전이를 건너뛰는 도우미가 다른 테스트로 번진다.
- 하지 마라: 기존 테스트의 기대 결과를 바꾸는 것. 이유: 대상 조건은 그대로여야 한다. 실패하는 기존 테스트가 있으면 멈추고 보고한다.
- 하지 마라: `upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew batchTest
./gradlew concurrencyTest
```
