# Step 3 — measure-refund-outage

## 목표

`order-cancel-pg-outage`를 고치기 전 코드와 이 브랜치 코드로 번갈아 재고, 결과를 `load-test/results/`의 문서 하나에 적는다.

## 관련 문서

- `docs/spec-harness/specs/member-refund-circuit/spec.md` — SC-001~SC-004, "측정 조건"
- `docs/spec-harness/specs/member-refund-circuit/scenarios.md` — SCN-016~SCN-019
- `load-test/README.md` — "측정 절차", "결과 기록 형식"
- `load-test/scenarios/order-cancel-pg-outage/README.md` — 구간과 결과 뽑는 법
- `load-test/results/2026-11-27-payment-pg-outage.md` — 같은 구간 기준으로 쓴 지난 결과 문서

## 검증 대상

- SCN-016 결제사가 승인·취소에 3분 답하지 않고 취소가 몰려도 30초 뒤부터 결제와 무관한 API는 평소 응답을 유지한다 (SC-001) — 결과 문서를 사람이 읽고 판정한다
- SCN-017 같은 측정을 고치기 전 코드로 돌리면 결제와 무관한 API가 함께 느려진다 (SC-002) — 결과 문서를 사람이 읽고 판정한다
- SCN-018 측정 뒤 서킷 거절로 남은 환불이 발송 배치·환불 대사로 모두 나가 모든 환불이 완료(SUCCEEDED)가 된다 (FR-003, SC-003) — 고친 코드 회차의 `after_exit=0`
- SCN-019 측정 뒤 환불 대조에서 두 번 나간 환불, 결제사 취소 없이 완료된 환불, 결제사 취소가 있는데 완료가 아닌 환불이 0건이다 (FR-002, SC-004) — 고친 코드 회차의 `after_exit=0`

## 구현 지시

1. 고치기 전 jar는 이 브랜치가 갈라진 develop 커밋으로 만들고, 고친 jar는 이 브랜치로 만든다. 만드는 동안 이 작업 트리의 파일을 바꾸지 않는다.
2. `load-test/README.md` "측정 절차"대로 로컬 MySQL·InfluxDB를 올리고 `load-test/run.sh order-cancel-pg-outage --jar before=<고치기 전 jar> --jar after=<고친 jar> --rounds 2`로 잰다. 회차마다 준비 주문 만들기와 측정 뒤 환불 대기가 있어 한 회차에 수십 분 걸리므로 background로 돌리고 끝날 때까지 기다린다.
3. 결과 문서 `load-test/results/<측정 날짜>-order-cancel-pg-outage.md`를 `load-test/README.md` "결과 기록 형식"대로 쓴다. 다음을 반드시 담는다.
   - 결제와 무관한 단계(장바구니 담기·주문·주문 조회·상품 목록 조회)의 "장애 전" 구간 p95와 "장애 30초 뒤~장애 끝" 구간 p95, 그 비율(구간은 `spec.md` "측정 조건"의 구간 표). 고치기 전·뒤 회차를 나란히 둔다
   - 평소 응답으로 돌아오기까지 걸린 시간(요청을 보낸 시각으로 10초씩 자른 p95가 장애 전 p95의 2배 안에 처음 들어온 시각)과 장애 3분 전체 p95
   - 장애 중 주문 취소의 응답 시간
   - 부하를 멈춘 뒤 환불이 0건이 되기까지 걸린 시간과 환불·결제 대조 결과
   - 취소 비율이 실제가 아니라 취소가 몰린 경우라는 것, 개발용 맥에서 고치기 전·뒤의 차이만 본다는 것
4. 결과를 SC-001~SC-004와 대조해 문서에 통과 여부를 적는다.
5. 아래 중 하나라도 있으면 결과 문서를 쓴 뒤 blocked로 보고한다: 고친 코드 회차가 "장애 30초 뒤~장애 끝" 구간 p95 2배 기준을 넘음, 고치기 전 코드 회차가 2배를 넘지 않음(문제를 재현하지 못함), 고친 코드 회차의 환불 대기·대조가 실패함(`after_exit`가 0이 아님), k6가 실패한 회차가 있음(`meta.txt`의 `k6_exit`가 0이 아님. 장애 스위치·준비 주문 실패 포함). 넘은 값과 회차 자료로 확인한 원인을 보고에 적는다.

## 주의사항

- 하지 마라: 기준을 넘은 회차를 빼고 다시 재서 좋은 회차만 남기는 것. 이유: 결과가 측정을 대표하지 않는다. 넘은 회차도 문서에 남기고 보고한다.
- 하지 마라: 측정을 위해 운영 코드나 서킷·배치 설정을 바꾸는 것. 이유: 고친 코드와 다른 코드를 재게 된다.
- 하지 마라: 고치기 전 코드 회차의 대조 실패를 고친 코드의 실패로 보고하는 것. 이유: 고치기 전 코드는 장애 중 취소가 결과 불명으로 쌓이는 것이 예상 결과이고, 대조 판정은 고친 코드 회차만 AC로 본다.
- 하지 마라: 시나리오·요구·완료 기준·ADR의 내부 식별자(`SCN-###`·`FR-###`·`SC-###`·`ADR-L#`)를 코드 주석·테스트 이름에 남기는 것. 이유: spec은 작업 후 아카이브되고 ADR 임시 번호는 Root Sync에서 사라져, 코드만 남았을 때 가리킬 곳이 없다. 근거가 필요하면 문장으로 적는다. 결과 문서(`load-test/results/`)는 코드가 아니라 대상이 아니다.

## Acceptance Criteria

결과 문서가 있고, 모든 회차의 k6가 끝까지 돌았는지(`k6_exit=0`)와 고친 코드의 두 회차 모두 환불 대기·대조가 통과했는지(`after_exit=0`) 본다. `grep -v`로 끝나는 두 명령은 0이 아닌 값을 찾는다. 그런 줄이 없으면 `grep -v`가 종료 코드 1로 끝나므로 기대 종료 코드가 1이다.

```bash
ls load-test/results/*-order-cancel-pg-outage.md
grep -q "after_exit=0" load-test/runs/*-order-cancel-pg-outage-after-r1/meta.txt
grep -q "after_exit=0" load-test/runs/*-order-cancel-pg-outage-after-r2/meta.txt
# expect: 1
grep -h "after_exit=" load-test/runs/*-order-cancel-pg-outage-after-r*/meta.txt | grep -v "after_exit=0$"
grep -q "k6_exit=" load-test/runs/*-order-cancel-pg-outage-before-r1/meta.txt
# expect: 1
grep -h "k6_exit=" load-test/runs/*-order-cancel-pg-outage-*/meta.txt | grep -v "k6_exit=0$"
```
