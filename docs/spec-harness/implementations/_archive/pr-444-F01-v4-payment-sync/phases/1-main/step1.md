# Step 1 — confirm-new-scenario-tests

> **헤더 문자열을 바꾸지 마라.** `## Acceptance Criteria`는 검증 스크립트가 정확히 이 문자열로 찾고,
> 코드블록은 ` ```bash ` 또는 ` ```sh `만 인정한다. 어긋나면 AC가 0개로 읽혀 검증이 실패로 처리된다.

## 목표

F01-v4에서 새로 생긴 시나리오의 서버 쪽 결과를 기존 테스트가 단언하고, 그 테스트가 지금 코드에서 통과하는지 확인한다. 운영 코드는 바꾸지 않는다.

## 관련 문서

- `docs/spec-harness/implementations/F01-v4-payment-sync/upstream/scenarios.md` — F01-SCN-079~089의 문장
- `docs/spec-harness/implementations/F01-v4-payment-sync/verification.md` — 각 시나리오의 확인 방법
- `docs/spec-harness/implementations/_archive/pr-437-toss-payment/verification.md` — 기준 버전의 확인 방법과 플랫폼 시나리오(P-SCN-014)
- `docs/spec-harness/implementations/F01-v4-payment-sync/spec.md` — 이번 범위와 Clarifications

## 검증 대상

서버 쪽 결과(API 응답)만 확인한다. 화면은 웹이 확인한다.

- F01-SCN-079 입력 제약을 어긴 결제 시작·승인 요청은 `INVALID_REQUEST` (F01-FR-001, F01-FR-003)
- F01-SCN-080 남의 주문이나 없는 주문의 결제 시작은 주문을 찾을 수 없다 (F01-FR-018, F01-SC-008)
- F01-SCN-081 남의 결제 번호나 없는 결제 번호의 승인 요청·결제 상태 조회는 그 시도의 상태와 상관없이 결제를 찾을 수 없다 (F01-FR-018, F01-SC-008)
- F01-SCN-082 결제가 완료된 주문의 결제 시작은 이미 결제된 주문이라는 거부 (F01-FR-010)
- F01-SCN-083 확인 중인 시도가 있는 주문의 결제 시작은 결제 결과 확인 중이라는 거부 (F01-FR-005)
- F01-SCN-084 결제할 수 없는 주문의 결제 시작·승인 요청은 다시 주문해야 한다는 거부 (F01-FR-011)
- F01-SCN-085 중단인 시도의 승인 요청은 끝난 결제라는 거부 (F01-FR-012)
- F01-SCN-086 같은 결제 멱등 키로 다시 보낸 결제 시작은 결제 대기가 아닌 시도를 그 상태로 돌려준다 (F01-FR-006)
- F01-SCN-087 승인 요청이나 결제 상태 조회는 결제사 답을 반영하기 전에 완료를 돌려주지 않는다 (F01-FR-003)
- F01-SCN-088 만료 시점이 지난 주문의 결제 대기는 결제 시작이나 승인 요청 없이 조회만 해도 중단 (F01-FR-011)
- F01-SCN-089 다른 결제 멱등 키로 동시에 시작한 두 시도에 승인 요청을 보내면 한 시도는 결제 상태 조회에서 중단이고 결제사 승인은 많아야 하나 (F01-FR-005, F01-SC-003)

## 구현 지시

1. 검증 대상의 시나리오마다 `verification.md`가 가리키는 기존 테스트를 찾아, 그 테스트가 시나리오가 적은 값·결과를 단언하는지 확인한다. "F01-SCN-0xx와 같다"고 적힌 줄은 그 시나리오의 테스트를 본다. F01-SCN-089는 줄에 적힌 세 확인 방법을 모두 본다.
2. 결과를 단언하는 테스트가 없거나 단언이 시나리오보다 좁으면, 그 시나리오를 맡은 기존 테스트 클래스에 시나리오의 값으로 단언을 더한다. 운영 코드를 고쳐야 통과한다면 고치지 말고 `status: blocked`로 끝내고, 요약에 시나리오와 결과를 적는다.
3. 아래 Acceptance Criteria를 돌려 통과를 확인한다. 통합·동시성 테스트는 Docker가 필요하다.
4. spec에 없는 예외를 만나면 `docs/conventions/exception.md`의 "공통 처리를 먼저 고른다"를 따르고, 공통 처리로 둔 것은 `docs/spec-harness/implementations/F01-v4-payment-sync/common-handling-checks.md`에 적는다. `spec.md` Clarifications에 이미 공통 처리로 정한 것은 멈추지 않는다. 그 밖의 예외는 "적지 않은 예외는 공통 처리를 따른다"는 규칙을 승인받지 않았으므로 멈추고 보고한다.

## 주의사항

- 하지 마라: `src/main/` 아래 파일을 고치는 것. 이유: 이 step은 기존 테스트가 새 시나리오를 확인하는지만 본다. 운영 코드 변경은 step 2가 맡는다.
- 하지 마라: 빠진 단언을 더하는 것 말고 기존 테스트를 바꾸거나 지우는 것. 이유: 기준 버전 시나리오의 확인이 함께 약해질 수 있다.
- 하지 마라: `upstream/`을 고치는 것. 이유: 가져온 기능 spec은 읽기만 한다.

## Acceptance Criteria

```bash
./gradlew test
./gradlew integrationTest
./gradlew batchTest
./gradlew concurrencyTest
```
