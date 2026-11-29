# 가짜 결제사

부하 측정에서 진짜 결제사 대신 부르는 서버다. 네이버페이의 승인·취소·이력 조회 요청에 같은 형식으로 답한다. 진짜 결제사 테스트 환경에는 부하를 줄 수 없고, 지연·응답 없음·5xx를 마음대로 만들 수도 없어서 둔다.

결제를 쓰는 시나리오는 `before.sh`에서 이 폴더의 `start.sh`를, `after.sh`에서 `verify.sh`를 부른다. `start.sh`가 회차마다 새로 띄우고, `verify.sh`가 대조한 뒤 내린다. 직접 띄울 때는 저장소 루트에서 실행한다.

```bash
python3 load-test/fake-pg/server.py
```

앱이 이 서버를 부르게 하려면 앱을 띄울 때 결제사 주소 세 개를 바꾼다. `start.sh`가 이 값을 출력하면 `run.sh`가 앱 환경 변수로 넘긴다.

| 환경 변수 | 값 |
|---|---|
| `LOCAL_NAVERPAY_APPROVAL_URL` | `http://127.0.0.1:18090/approve` |
| `LOCAL_NAVERPAY_CANCEL_URL` | `http://127.0.0.1:18090/cancel` |
| `LOCAL_NAVERPAY_PAYMENT_HISTORY_URL` | `http://127.0.0.1:18090/history/{paymentId}` |

---

## 결제 번호

결제창이 없으므로 결제 번호(`paymentId`)는 k6가 `FAKE.<결제 키>.<금액>.<회원 번호>` 형식으로 만든다. 승인 요청이 오면 가짜 결제사는 번호를 점(`.`)으로 나눠 읽고, 그 결제 키·금액·회원 번호로 승인했다고 답한다. 우리 서버는 승인 응답의 결제 키와 금액을 자기 기록과 대조하므로, 번호에 담긴 값이 틀리면 승인이 거절된다.

같은 결제 번호로 승인이 다시 오면 진짜 결제사처럼 `AlreadyComplete`로 답한다. 취소는 남은 금액을 넘으면 `OverRemainAmount`로, 같은 멱등키가 다시 오면 앞 응답을 409와 함께 그대로 답한다.

---

## 기록

`GET http://127.0.0.1:18090/__stats`가 받은 요청과 처리 결과의 건수를, `GET http://127.0.0.1:18090/__approved`가 승인한 결제의 결제 키 목록을, `GET http://127.0.0.1:18090/__cancels`가 실행한 취소 목록을 돌려준다. `verify.sh`가 이 값을 DB와 대조한다.

`__cancels`의 항목은 결제 번호(`paymentId`), 우리 서버가 보낸 환불 시도 키(`merchantPayTransactionKey`), 금액(`amount`)이다. 실제로 실행한 취소만 담고, 같은 멱등키의 재요청(409)처럼 취소를 다시 실행하지 않은 요청은 담지 않는다.

| 항목 | 뜻 |
|---|---|
| `approve_calls` / `approve_succeeded` / `approve_succeeded_amount` | 승인 요청 수 / 승인한 수 / 승인한 금액 합 |
| `approve_repeated` | 이미 승인한 결제에 승인이 다시 온 수 |
| `cancel_calls` / `cancel_succeeded` / `cancel_succeeded_amount` | 취소 요청 수 / 취소한 수 / 취소한 금액 합 |
| `history_calls` | 이력 조회 수 |
| `faults` | 아래 장애 설정으로 정상 처리하지 않은 요청 수 |
| `faults_config` / `faults_ever_on` | 지금 장애 설정 / 띄운 뒤 장애가 한 번이라도 켜졌는지. 정상으로 되돌려도 `true`로 남는다 |

기록은 메모리에만 있어 서버를 내리면 사라진다.

---

## 장애 넣기

엔드포인트(`APPROVE`·`CANCEL`·`HISTORY`)마다 띄울 때 환경 변수로 정하고, 측정 도중에는 아래 `POST /__fault`로 바꾼다. 기본값은 모두 장애 없음이다. 비율은 0~1이다.

| 환경 변수 | 뜻 |
|---|---|
| `FAKE_PG_<엔드포인트>_DELAY_MS` · `FAKE_PG_<엔드포인트>_DELAY_MAX_MS` | 모든 요청에 더하는 지연. 최대값을 더 크게 주면 요청마다 그 사이에서 무작위로 고른다 |
| `FAKE_PG_<엔드포인트>_ERROR_RATE` | 처리하지 않고 500으로 답하는 비율 |
| `FAKE_PG_<엔드포인트>_FAIL_RATE` · `FAKE_PG_<엔드포인트>_FAIL_CODE` | 처리하지 않고 실패 코드(기본 `Fail`)로 답하는 비율 |
| `FAKE_PG_<엔드포인트>_HANG_RATE` · `FAKE_PG_<엔드포인트>_HANG_MS` | 처리한 뒤 답하지 않고 붙잡는 비율과 시간(기본 70초). 우리 서버는 읽기 제한 시간에 끊겨 결과를 모르게 된다 |

`run.sh`의 `-e`로 주면 `start.sh`를 거쳐 가짜 결제사에 넘어간다. 예: 승인을 0.1~3초 사이로 무작위로 늦추고, 2%는 12초 붙잡는다. 12초는 우리 서버의 승인 읽기 제한 시간(10초)보다 길어, 그 승인은 결과를 모르는 결제가 된다.

```bash
load-test/run.sh popular-product-payment -e FAKE_PG_APPROVE_DELAY_MS=100 -e FAKE_PG_APPROVE_DELAY_MAX_MS=3000 \
  -e FAKE_PG_APPROVE_HANG_RATE=0.02 -e FAKE_PG_APPROVE_HANG_MS=12000
```

포트는 `FAKE_PG_PORT`(기본 18090)로 바꾼다.

측정 도중에 바꾸려면 `POST /__fault`에 엔드포인트와 바꿀 값을 JSON으로 보낸다. 값 이름은 `GET /__stats`의 `faults_config`와 같고(`delay_ms`·`delay_max_ms`·`error_rate`·`fail_rate`·`fail_code`·`hang_rate`·`hang_ms`), 준 값만 바뀐다. 바뀐 설정은 그다음 요청부터 적용되고, 응답으로 모든 엔드포인트의 설정을 돌려준다. 엔드포인트나 값이 잘못되면 400으로 답하고 아무것도 바꾸지 않는다. 예: 승인을 모두 70초 붙잡았다가 정상으로 되돌린다.

```bash
curl -X POST http://127.0.0.1:18090/__fault -d '{"endpoint": "APPROVE", "hang_rate": 1, "hang_ms": 70000}'
curl -X POST http://127.0.0.1:18090/__fault -d '{"endpoint": "APPROVE", "hang_rate": 0}'
```

`load-test/fake-pg/test_server.py`가 장애 설정이 이대로 동작하는지 확인한다. 저장소 루트에서 `python3 -I -m unittest discover -s load-test/fake-pg`로 돌린다.

---

## 대조 (`verify.sh`)

k6가 끝나면 서버가 남은 요청을 다 처리할 때까지 기다린다. k6가 측정 끝에 끊은 흐름의 요청도 서버는 계속 처리하기 때문이다. 가짜 결제사 호출 수와 DB의 주문·결제·환불 상태가 6초 동안 그대로이면 끝난 것으로 본다(최대 2분). 장애를 넣었으면 결과를 모르는 결제를 대사 배치가 확정할 때까지도 기다린다(최대 4분). 대사 배치는 1분마다 돌고, 승인을 부른 지 30초 지난 결제를 집는다.

그다음 가짜 결제사 기록과 DB를 대조해 회차 폴더의 `after.txt`에 남긴다. 판정하는 대조가 하나라도 어긋나면 그 회차는 실패로 끝난다.

| 대조 | 맞아야 하는 것 | 장애를 넣었을 때 |
|---|---|---|
| 결제가 두 번 성공한 주문 | 0건 | 판정 |
| 결제사가 승인했는데 DB에서 실패·반려·만료로 끝난 결제 | 0건. 돈은 나갔는데 우리가 실패로 처리한 결제다 | 판정 |
| DB에서 성공인데 결제사가 승인한 적 없는 결제 | 0건 | 판정 |
| 한 환불에 결제사 취소가 두 번 이상 실행된 환불 | 0건 | 판정 |
| DB에서 성공인데 결제사에 취소가 없는 환불 | 0건 | 판정 |
| 결제사가 취소했는데 DB에서 성공이 아닌 환불 | 0건 | 판정 |
| 결제 성공 수 | DB의 `SUCCEEDED` 결제 수 = 가짜 결제사가 승인한 수 | 참고만 |
| 결과를 모르는 결제 | `IN_PROGRESS`·`UNKNOWN` 결제가 0건 | 참고만 |
| 이미 승인된 결제에 다시 온 승인 | 0건 | 참고만 |
| 환불 금액 합 | DB에 열린 환불의 금액 합 = 그중 `SUCCEEDED` 환불의 금액 합 = 가짜 결제사가 취소한 금액 합 | 참고만 |
| 성공으로 끝나지 않은 환불 | 0건 | 참고만 |

장애를 넣었다는 것은 가짜 결제사를 띄운 뒤 답을 안 하거나(`HANG_RATE`) 실패로 답하는(`ERROR_RATE`·`FAIL_RATE`) 설정, 또는 지연 최대값이 10초 이상인 설정이 한 번이라도 있었던 경우다(`__stats`의 `faults_ever_on`). 측정 끝에 정상으로 되돌려 놓았어도 장애 동안 생긴 결과 불명 결제는 남을 수 있어 "참고만" 대조는 판정하지 않는다.

환불 대조는 `__cancels`의 시도 키(사건 키 뒤에 `-`와 시도 번호를 붙인 값)를 환불 사건 키(`refund_key`)로 묶어 DB 환불과 한 건씩 비교한다. 건수 합계로만 보면 한 환불이 두 번 나가고 다른 환불이 안 나갔을 때 맞아 보이기 때문이다. 판정은 `refund_ledger.py`가 하고, 어긋난 환불의 `refund_key`를 `after.txt`에 함께 남긴다. 취소가 없는 시나리오에서는 세 대조 모두 0건이다.

k6가 받은 승인 성공 수와 환불 금액은 참고로만 보여 준다. 끊긴 흐름의 요청도 서버는 처리하므로 k6 숫자가 DB보다 작게 나온다.

---

## 환불 기다리기 (`wait-refunds.sh`)

측정 뒤 처리 중인 환불(`READY`·`IN_PROGRESS`·`UNKNOWN`)이 0건이 될 때까지 5초마다 DB를 센다. 측정 뒤 완료는 "모든 환불이 `SUCCEEDED`"라서, 0건이 됐을 때 `MANUAL_REVIEW` 환불이 있으면 그 건수를 출력하고 1로 끝난다. 없으면 걸린 시간을 출력하고 0으로 끝난다. 상한을 넘으면 남은 건수를 출력하고 1로 끝난다.

```bash
load-test/fake-pg/wait-refunds.sh [--limit-minutes N]
```

상한은 기본 60분이다. 약 3,600건을 1분에 100건씩 보내는 발송 배치에 결과 불명 환불의 대사 유예를 더한 값이다. 0을 주면 기다리지 않고 한 번만 확인한다. 판정은 `refund_ledger.py`가 하며, `test_refund_ledger.py`가 대조와 함께 확인한다.

---

## 처리 한계

맥(Apple M2 Pro)에서 승인 요청만 초당 1,200건 30초 보냈을 때 모두 성공했고 p99가 1.44ms였다. 결제 시나리오들에서 서버가 승인을 부르는 속도보다 넉넉히 커서, 장애를 넣지 않은 측정에서는 가짜 결제사가 병목이 되지 않는다. 지연을 넣으면 요청마다 스레드 하나가 그 시간 동안 붙잡힌다.
