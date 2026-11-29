# Step 1 — refund-ledger-check

## 목표

부하 측정 뒤 환불이 모두 나갔는지 기다려 확인하고, 가짜 결제사의 취소 기록과 DB의 환불을 한 건씩 대조하는 도구를 만든다. 다음 step의 시나리오가 측정 뒤에 이 도구를 부른다.

## 관련 문서

- `docs/spec-harness/specs/member-refund-circuit/spec.md` — SC-003, SC-004
- `docs/spec-harness/specs/member-refund-circuit/scenarios.md` — SCN-018, SCN-019
- `docs/spec-harness/specs/member-refund-circuit/architecture.md` — "부하 측정 구성"의 측정 뒤 확인·환불 대조
- `load-test/README.md` — "시나리오 작성 규칙", "디렉토리 구조"
- `load-test/fake-pg/README.md`, `load-test/fake-pg/server.py` — 취소 기록(`payments[...]['cancels']`의 `merchantPayTransactionKey`), `GET /__stats`
- `load-test/fake-pg/verify.sh` — 지금의 결제·환불 대조와 종료 코드 규칙
- `load-test/fake-pg/test_server.py`
- `src/main/java/com/commerce/payment/domain/Refund.java` — 환불 키(`refund_key`)와 시도 키(사건 키 + 구분자 + 시도 번호)의 관계
- `src/main/java/com/commerce/payment/infrastructure/pg/naverpay/client/GatewayClient.java` — 취소 요청의 `merchantPayTransactionKey`에 시도 키가 실린다

## 검증 대상

- SCN-018 측정 뒤 서킷 거절로 남은 환불이 발송 배치·환불 대사로 모두 나가 모든 환불이 완료(SUCCEEDED)가 된다 (FR-003, SC-003) — 기다리는 도구와 상한, 그 판정 테스트
- SCN-019 측정 뒤 환불 대조에서 두 번 나간 환불, 결제사 취소 없이 완료된 환불, 결제사 취소가 있는데 완료가 아닌 환불이 0건이다 (FR-002, SC-004) — 대조 도구와 그 판정 테스트

이 step은 도구와 그 판정 테스트를 만든다. 측정 자체의 판정은 step 3의 측정 결과로 한다.

## 구현 지시

1. 대조·대기 판단을 셸 안에 묻지 않고 작은 Python 모듈(예: `load-test/fake-pg/refund_ledger.py`)로 둔다. DB·가짜 결제사에서 값을 읽는 부분은 스크립트에 남기고, 모듈은 읽어 온 값만 받아 판정한다. 그 모듈을 입력 몇 건으로 직접 돌리는 테스트부터 `load-test/fake-pg/`의 unittest에 쓴다. 확인할 경우는 다섯이다.
   - 환불마다 결제사 취소가 하나: 세 항목 모두 0건
   - 한 환불(같은 사건 키)에 시도 키가 다른 취소가 둘: "두 번 실행" 1건
   - DB는 `SUCCEEDED`인데 결제사에 그 환불의 취소가 없음: 1건
   - 결제사에 취소가 있는데 DB가 `SUCCEEDED`가 아님: 1건
   - 대기 판단: 상한 안에 `READY`·`IN_PROGRESS`·`UNKNOWN`이 0이 되고 `MANUAL_REVIEW`가 없으면 성공과 걸린 시간, 상한을 넘으면 남은 건수와 실패, 0이 됐는데 `MANUAL_REVIEW`가 1건이라도 있으면 그 건수와 실패
2. 가짜 결제사가 받은 취소를 시도 키와 함께 내주는 조회를 더한다(예: `GET /__cancels`). 각 항목은 결제 번호, `merchantPayTransactionKey`, 금액이다. 실제로 실행된 취소만 담고, 같은 멱등키의 재요청(409)은 담지 않는다. `test_server.py`에 이 조회의 테스트를 더한다.
3. 측정 뒤 환불을 기다리는 스크립트를 `load-test/fake-pg/`에 둔다. DB에서 `READY`·`IN_PROGRESS`·`UNKNOWN` 환불 수를 일정 간격으로 세어 0이 되면 `MANUAL_REVIEW` 환불 수를 센다. 0이면 걸린 시간을 출력하고 0으로 끝나고, 1건 이상이면 그 건수를 출력하고 0이 아닌 값으로 끝난다. 측정 뒤 완료의 정의는 "모든 환불이 `SUCCEEDED`"다. 상한(기본 60분, 옵션으로 바꿀 수 있다)을 넘으면 남은 건수를 출력하고 0이 아닌 값으로 끝난다. 상한 60분은 약 3,600건을 1분에 100건씩 보내는 발송 배치에 결과 불명 건의 환불 대사 유예까지 더한 값이다.
4. 환불 대조를 `verify.sh`에 더한다. 판정은 1의 모듈을 부른다. 가짜 결제사의 취소 목록을 시도 키에서 사건 키(`refund_key`)로 묶어 DB 환불과 비교하고, 다음 셋을 각각 센다. 모두 0이어야 통과다.
   - 한 환불에 결제사 취소가 두 번 이상 실행된 건
   - 우리 쪽은 `SUCCEEDED`인데 결제사에 그 환불의 취소가 없는 건
   - 결제사에는 취소가 있는데 우리 쪽이 `SUCCEEDED`가 아닌 건
   기존 결제 대조와 환불 금액 대조는 그대로 둔다.
5. `load-test/fake-pg/README.md`에 새 조회와 스크립트를 적는다.

## 주의사항

- 하지 마라: 대조·대기 판정을 셸 스크립트 안에만 두는 것. 이유: 판정이 틀려도 돌려 볼 테스트가 없어, 환불이 두 번 나가도 측정이 통과로 기록된다.
- 하지 마라: 대조를 건수 합계로만 하는 것. 이유: 한 환불이 두 번 나가고 다른 환불이 안 나가면 합계는 맞아 보인다. 환불 한 건씩 묶어 봐야 이중환불이 드러난다.
- 하지 마라: 기다리는 스크립트가 상한 없이 도는 것. 이유: 환불 하나가 오류로 결과 불명에 머물면 측정이 끝나지 않는다.
- 하지 마라: `MANUAL_REVIEW`를 끝난 상태로 보고 통과시키는 것. 이유: 자동으로 더 진행하지 않아 돈이 돌아가지 않은 상태라, 이것을 통과로 두면 환불 대조 세 항목에도 걸리지 않아 측정이 "모두 완료"로 기록된다.
- 하지 마라: 기존 시나리오(`payment-baseline`·`payment-pg-outage` 등)가 쓰는 `verify.sh`의 판정을 바꾸거나 느리게 만드는 것. 이유: 그 시나리오들의 지난 결과와 비교할 수 없게 된다. 새 대조는 취소가 있을 때만 의미가 있고, 기존 시나리오에서도 0건으로 통과해야 한다.
- 하지 마라: 시나리오·요구·완료 기준·ADR의 내부 식별자(`SCN-###`·`FR-###`·`SC-###`·`ADR-L#`)를 코드 주석·테스트 이름에 남기는 것. 이유: spec은 작업 후 아카이브되고 ADR 임시 번호는 Root Sync에서 사라져, 코드만 남았을 때 가리킬 곳이 없다. 근거가 필요하면 문장으로 적는다. 결과 문서(`load-test/results/`)는 코드가 아니라 대상이 아니다.

## Acceptance Criteria

```bash
python3 -I -m unittest discover -s load-test/fake-pg
bash -n load-test/fake-pg/verify.sh
```
