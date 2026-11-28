# Step 3 — measure-outage-before-after

## 목표

`payment-pg-outage`를 고치기 전 코드와 이 브랜치 코드로 번갈아 재고, 결과를 `load-test/results/`의 문서 하나에 적는다.

## 관련 문서

- `docs/spec-harness/specs/payment-approval-isolation/spec.md` — SC-001~SC-004
- `docs/spec-harness/specs/payment-approval-isolation/scenarios.md` — SCN-020~SCN-022
- `docs/spec-harness/specs/payment-approval-isolation/architecture.md` — "부하 측정 구성 (`2-measure`)"
- `load-test/README.md` — 측정 절차, 결과 기록 형식
- `load-test/scenarios/payment-pg-outage/README.md` (step 2)
- `load-test/results/2026-11-26-popular-product-payment.md` — 결과 문서의 형식

## 검증 대상

- SCN-020 결제사가 3분 멈춰도 30초 뒤부터 결제와 무관한 API는 평소 응답을 유지하고, 회복 뒤 승인이 다시 성공한다 (SC-001, SC-003) — 결과 문서를 사람이 읽고 판정한다
- SCN-021 같은 측정을 고치기 전 코드로 돌리면 결제와 무관한 API가 함께 느려진다 (SC-002) — 결과 문서를 사람이 읽고 판정한다
- SCN-022 결제사 장애 측정 뒤 결제 대조에서 돈이 어긋난 결제가 0건이다 (FR-003, SC-004) — 아래 Acceptance Criteria가 고친 코드 회차의 대조 결과로 확인한다

## 구현 지시

1. 고치기 전 jar는 이 브랜치가 갈라진 develop 커밋으로 만들고, 고친 jar는 이 브랜치로 만든다. 만드는 동안 이 작업 트리의 파일을 바꾸지 않는다.
2. `load-test/README.md` "측정 절차"대로 로컬 MySQL·InfluxDB를 올리고 `load-test/run.sh payment-pg-outage --jar before=<고치기 전 jar> --jar after=<고친 jar> --rounds 2`로 잰다. 한 번에 수십 분 걸리므로 background로 돌리고 끝날 때까지 기다린다.
3. 결과 문서 `load-test/results/<측정한 날짜>-payment-pg-outage.md`에 적는다.
   - 측정 조건(트래픽 가정, 구간, 장애 설정, 서킷 값, 머신)
   - 회차별로 장바구니 담기·주문·주문 조회·상품 목록 조회의 구간별 p95와, 장애 30초~3분 p95가 장애 전 p95의 2배 안인지
   - 다른 API가 평소 응답으로 돌아오기까지 걸린 시간(요청을 보낸 시각으로 10초씩 자른 p95가 장애 전 p95의 2배 안에 처음 들어온 시각), 장애 3분 전체 p95
   - 회복 뒤 첫 승인 성공 시각과 그것이 2분 안인지
   - 고친 회차의 앱 로그에서 서킷 열림·반열림·닫힘 시각
   - 회차마다 장애가 실제로 켜졌는지(`GET /__stats`의 장애 이력)
   - 회차별 결제 대조 결과
   - 기준을 넘은 값이 있으면 그 값과, 회차 자료로 확인한 원인

   결과 문서를 쓴 뒤 고친 문서는 저장소의 `doc-review` skill 기준(처음 읽는 사람이 바로 이해하는가)으로 다시 읽는다.
4. 측정이 끝나면 띄운 앱·가짜 결제사가 남지 않았는지 확인하고, 이 step에서 올린 컨테이너를 내린다.
5. 아래 중 하나라도 있으면 결과 문서를 쓴 뒤 blocked로 보고한다: 고친 코드 회차가 장애 30초~3분 p95 2배 기준을 넘음, 고친 코드 회차에서 회복 뒤 2분 안에 승인 성공이 없음, 고치기 전 코드 회차가 2배를 넘지 않음(문제를 재현하지 못함), k6가 실패한 회차가 있음(`meta.txt`의 `k6_exit`가 0이 아님. 장애 스위치 호출 실패 포함). 넘은 값과 회차 자료로 확인한 원인을 보고에 적는다.

## 주의사항

- 하지 마라: 기준을 넘은 회차를 빼거나 다시 재서 좋은 회차만 적는 것. 이유: 이 문서가 고친 효과의 근거다. 다시 쟀으면 모든 회차를 적고 왜 다시 쟀는지 적는다.
- 하지 마라: 다른 날 결과의 절대 수치와 비교하는 것. 이유: 응답 시간은 머신 상태에 따라 크게 달라져, 같은 시간대에 번갈아 잰 회차끼리만 비교한다.
- 하지 마라: `.env.local`이나 앱 로그의 비밀 값을 결과 문서·출력에 옮기는 것. 이유: 결과 문서는 저장소에 커밋된다.
- 하지 마라: 대조가 어긋났는데 결과 문서만 쓰고 끝내는 것. 이유: 돈이 어긋난 결제가 생겼다는 뜻이므로 원인을 사람이 판단해야 한다. blocked로 보고한다.

## Acceptance Criteria

결과 문서가 있고, 모든 회차의 k6가 끝까지 돌았는지(`k6_exit=0`)와 고친 코드의 두 회차 모두 결제 대조가 통과했는지(`after_exit=0`) 본다. `grep -v`로 끝나는 두 명령은 0이 아닌 값을 찾는다. 그런 줄이 없으면 `grep -v`가 종료 코드 1로 끝나므로 기대 종료 코드가 1이다.

```bash
ls load-test/results/*-payment-pg-outage.md
grep -q "after_exit=0" load-test/runs/*-payment-pg-outage-after-r1/meta.txt
grep -q "after_exit=0" load-test/runs/*-payment-pg-outage-after-r2/meta.txt
# expect: 1
grep -h "after_exit=" load-test/runs/*-payment-pg-outage-after-r*/meta.txt | grep -v "after_exit=0$"
grep -q "k6_exit=" load-test/runs/*-payment-pg-outage-before-r1/meta.txt
# expect: 1
grep -h "k6_exit=" load-test/runs/*-payment-pg-outage-*/meta.txt | grep -v "k6_exit=0$"
```
