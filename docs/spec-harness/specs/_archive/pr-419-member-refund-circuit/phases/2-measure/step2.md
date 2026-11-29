# Step 2 — refund-outage-scenario

## 목표

결제사가 승인·취소에 3분 동안 답하지 않는 사이 결제 완료 주문의 취소가 몰릴 때, 결제와 무관한 API가 어떻게 응답하는지 재는 부하 시나리오 `order-cancel-pg-outage`를 만든다.

## 관련 문서

- `docs/spec-harness/specs/member-refund-circuit/spec.md` — SC-001~SC-004, "측정 조건"
- `docs/spec-harness/specs/member-refund-circuit/scenarios.md` — SCN-016~SCN-019
- `docs/spec-harness/specs/member-refund-circuit/architecture.md` — "부하 측정 구성"
- `load-test/README.md` — "측정 절차", "시나리오 작성 규칙", "시나리오 목록"
- `load-test/scenarios/payment-pg-outage/` — 구간·속도·장애 스위치·응답 판정을 그대로 가져올 시나리오(`scenario.js`, `README.md`)
- `load-test/lib/payment.js`, `load-test/lib/common.js` — 결제 흐름과 공통 함수
- step 1의 환불 대기 스크립트와 `verify.sh` 환불 대조
- `docs/api-spec.md` — `POST /orders/{orderId}/cancel` 요청·응답

## 검증 대상

- SCN-016 결제사가 승인·취소에 3분 답하지 않고 취소가 몰려도 30초 뒤부터 결제와 무관한 API는 평소 응답을 유지한다 (SC-001) — 구간 metric과 취소 응답 시간 기록
- SCN-017 같은 측정을 고치기 전 코드로 돌리면 결제와 무관한 API가 함께 느려진다 (SC-002) — 같은 시나리오를 두 코드에 돌릴 수 있게 한다
- SCN-018 측정 뒤 서킷 거절로 남은 환불이 발송 배치·환불 대사로 모두 나가 모든 환불이 완료(SUCCEEDED)가 된다 (FR-003, SC-003) — `after.sh`가 기다린다
- SCN-019 측정 뒤 환불 대조에서 두 번 나간 환불, 결제사 취소 없이 완료된 환불, 결제사 취소가 있는데 완료가 아닌 환불이 0건이다 (FR-002, SC-004) — `after.sh`가 대조한다

이 step은 시나리오만 만든다. 실제 판정은 step 3의 측정 결과로 한다.

## 구현 지시

1. `load-test/scenarios/order-cancel-pg-outage/`를 만든다. 구간 시각, 흐름 초당 20, 상품 목록 조회 초당 200, 장애 스위치, 응답 판정은 `payment-pg-outage`와 같게 둔다. 두 시나리오가 함께 쓸 코드가 생기면 `lib/`로 옮긴다. 복사본은 한쪽만 고치면 두 측정을 비교할 수 없게 된다.
2. k6 `setup()`이 결제 완료 주문 약 3,600건(장애 3분 × 초당 20건)을 실제 결제 흐름(장바구니 담기 → 주문 → 결제 시작 → 승인)으로 만든다. 가짜 결제사가 결제를 메모리에 기억해야 취소를 받으므로 DB 시드로 넣지 않는다. 요청은 묶어 보내 준비 시간을 줄이고, 준비한 주문 수가 모자라면 측정을 시작하지 않고 실패로 끝낸다.
3. 장애 구간(`spec.md` "측정 조건"의 구간 표) 동안 준비한 주문을 초당 20건 취소하는 scenario를 더한다. 주문 하나는 한 번만 취소한다. 취소 응답은 200(취소 성공, 환불 진행 상태 `COMPLETED` 또는 `IN_PROGRESS`)을 예상한 응답으로 센다. 취소 응답 시간을 구간 metric으로 남긴다.
4. 장애 스위치가 승인(`APPROVE`)과 취소(`CANCEL`)를 함께 켜고 끈다. 붙잡는 시간은 우리 서버의 읽기 제한 시간보다 길게 둔다. 켜기·끄기 응답이 200이 아니면 k6를 실패로 끝낸다.
5. `before.sh`는 가짜 결제사를 띄우는 기존 스크립트를 가리킨다. `after.sh`는 step 1의 환불 대기 스크립트를 먼저 돌리고, 끝나면 `verify.sh`로 결제·환불을 대조한다. 대조가 끝난 뒤 step 1의 판정 모듈로 "모든 환불이 `SUCCEEDED`"를 한 번 더 확인하고 가짜 결제사를 내린다. `verify.sh`가 결제 정리를 기다리는 사이 결제 대사가 반려 환불을 새로 만들 수 있어서다. 대기가 상한을 넘거나, 대조가 틀리거나, 마지막 확인에서 `SUCCEEDED`가 아닌 환불이 있으면 0이 아닌 값으로 끝난다. 환불이 0건이 되기까지 걸린 시간을 `after.txt`에 남긴다.
6. 시나리오 `README.md`에 측정 조건, 구간, 장애 스위치, 준비 주문, 측정 뒤 확인, 결과 뽑는 법을 적는다. `load-test/README.md` "시나리오 목록"에 이 시나리오를 더한다. 취소 비율이 실제가 아니라 취소가 몰린 경우라는 것을 적는다.

## 주의사항

- 하지 마라: 준비 주문을 장애 구간의 흐름에서 만드는 것. 이유: 결제사가 멈춰 있어 그 주문은 결제가 끝나지 않는다.
- 하지 마라: 취소 scenario가 같은 주문을 두 번 취소하는 것. 이유: 두 번째 취소는 재요청 응답이라 결제사를 부르지 않아 측정하려는 부하가 아니다.
- 하지 마라: 응답 시간을 threshold로 판정하는 것. 이유: 고치기 전 코드는 장애 동안 응답 시간이 크게 느는 것이 예상 결과이고, 판정은 결과 문서에서 한다.
- 하지 마라: 장애에 이력 조회(`HISTORY`)를 넣는 것. 이유: 완료 기준이 승인·취소 장애로 정해져 있고, 이력 조회까지 막으면 측정 중 환불 대사·결제 대사가 확정하지 못해 무엇이 응답 시간을 바꿨는지 가려진다.
- 하지 마라: 시나리오·요구·완료 기준·ADR의 내부 식별자(`SCN-###`·`FR-###`·`SC-###`·`ADR-L#`)를 코드 주석·테스트 이름에 남기는 것. 이유: spec은 작업 후 아카이브되고 ADR 임시 번호는 Root Sync에서 사라져, 코드만 남았을 때 가리킬 곳이 없다. 근거가 필요하면 문장으로 적는다. 결과 문서(`load-test/results/`)는 코드가 아니라 대상이 아니다.

## Acceptance Criteria

```bash
k6 inspect load-test/scenarios/order-cancel-pg-outage/scenario.js
test -f load-test/scenarios/order-cancel-pg-outage/README.md
test -x load-test/scenarios/order-cancel-pg-outage/before.sh
test -x load-test/scenarios/order-cancel-pg-outage/after.sh
grep -q "order-cancel-pg-outage" load-test/README.md
```
