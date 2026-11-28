# Step 2 — payment-pg-outage-scenario

## 목표

결제사가 3분 동안 승인에 답하지 않을 때 결제와 무관한 API가 어떻게 응답하는지 재는 부하 시나리오 `payment-pg-outage`를 만든다.

## 관련 문서

- `docs/spec-harness/specs/payment-approval-isolation/spec.md` — SC-001~SC-004, 측정 조건
- `docs/spec-harness/specs/payment-approval-isolation/interview.md` — 트래픽 가정의 근거
- `docs/spec-harness/specs/payment-approval-isolation/architecture.md` — "부하 측정 구성 (`2-measure`)"
- `docs/spec-harness/specs/payment-approval-isolation/scenarios.md` — SCN-020~SCN-022
- `load-test/README.md` — 시나리오 작성 규칙, 측정 절차, 결과 기록 형식
- `load-test/scenarios/payment-baseline/` — 같은 결제 흐름, `before.sh`·`after.sh`·`seed.sql`
- `load-test/scenarios/popular-product-payment/` — 다른 시나리오의 파일을 가리키는 방식
- `load-test/lib/common.js`, `load-test/lib/payment.js`
- step 1의 `POST /__fault`

## 검증 대상

시나리오가 아니라 SCN-020·SCN-021·SCN-022를 돌리기 위한 부하 시나리오 준비다. 아래는 시나리오가 그렇게 짜였는지 보는 항목이고, 판정은 step 3이 한다.

- k6 scenario 셋이 함께 돈다: `payment-baseline`과 같은 결제 흐름 초당 20건, 상품 목록 조회 초당 200건, 장애 스위치
- 정상 1분 → 장애 3분(승인 붙잡기 비율 100%, 붙잡는 시간 70초. 붙잡기는 가짜 결제사가 승인을 처리한 뒤 정해진 시간 동안 답하지 않는 장애다) → 회복 2분
- 장애 켜기·끄기 호출이 실패하면 그 회차가 실패로 끝난다
- 요청을 보낸 시각으로 장애 전 1분, 장애 시작 0~30초, 장애 30초~3분, 회복 뒤 2분을 나눠 장바구니 담기·주문·주문 조회·상품 목록 조회·승인의 응답 시간을 따로 쌓는다. 10초씩 자른 p95와 회복 뒤 첫 승인 성공 시각을 뽑을 수 있게 남긴다
- 측정 뒤 가짜 결제사 기록과 DB를 대조한다

## 구현 지시

1. `load-test/scenarios/payment-pg-outage/`에 `scenario.js`, `README.md`, 그리고 `payment-baseline`의 `before.sh`·`after.sh`·`seed.sql`을 가리키는 링크를 둔다.
2. 결제 흐름은 `lib/payment.js`의 것을 쓴다. 장애 스위치는 장애 시작·끝 시각에 가짜 결제사의 `POST /__fault`를 부르고, 응답이 200이 아니면 k6 실행을 실패로 끝낸다(예: `exec.test.abort`). 장애가 들어가지 않은 회차가 완료 기준을 거짓으로 채우지 않게 하려는 것이다.
3. 구간은 요청을 보낸 시각으로 정한다. 응답을 받은 시각으로 나누면 장애 동안 10초 넘게 걸린 요청이 다음 구간으로 밀려 구간 수치가 섞인다.
4. 장애 동안의 503(`PAYMENT-503-1`)과 결과 불명(`PAYMENT_RESULT_PENDING`) 응답은 이 시나리오에서 예상한 응답으로 센다. 응답 시간은 threshold로 판정하지 않고 기록한다.
5. `README.md`에 구간표(구간, 시간, 요청, 보는 metric), 실행 명령, 고치기 전·뒤 비교 명령(`load-test/run.sh payment-pg-outage --jar before=<develop jar> --jar after=<이 브랜치 jar> --rounds 2`)을 적는다. `load-test/README.md`에 시나리오 목록이 있으면 더한다. 고친 문서는 저장소의 `doc-review` skill 기준(처음 읽는 사람이 바로 이해하는가)으로 다시 읽는다.

## 주의사항

- 하지 마라: 응답 시간 p95를 threshold로 두는 것. 이유: 고치기 전 코드는 이 기준을 넘는 것이 예상 결과라 회차가 실패로 끝나고, 처음 재는 시나리오는 응답 시간을 기록만 한다는 저장소 규칙이 있다.
- 하지 마라: `payment-baseline`의 결제 흐름이나 대조 스크립트를 복사해 고치는 것. 이유: 같은 흐름을 두 곳에서 고치면 갈라진다. 다른 것이 필요하면 `lib/`의 공용 코드를 고친다.
- 하지 마라: 승인 외의 엔드포인트(취소·이력 조회)에 장애를 넣는 것. 이유: issue가 다루는 것은 승인 요청이 요청 스레드를 쥐는 경우다.

## Acceptance Criteria

```bash
k6 inspect load-test/scenarios/payment-pg-outage/scenario.js
test -f load-test/scenarios/payment-pg-outage/README.md
test -x load-test/scenarios/payment-pg-outage/before.sh
test -x load-test/scenarios/payment-pg-outage/after.sh
```
