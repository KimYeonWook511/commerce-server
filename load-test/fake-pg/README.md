# 가짜 결제사

부하 측정에서 진짜 결제사 대신 부르는 서버다. 네이버페이의 승인·취소·이력 조회 요청에 같은 형식으로 답한다. 진짜 결제사 테스트 환경에는 부하를 줄 수 없고, 지연·응답 없음·5xx를 마음대로 만들 수도 없어서 둔다.

결제를 쓰는 시나리오의 `before.sh`가 회차마다 새로 띄우고 `after.sh`가 내린다. 직접 띄울 때는 저장소 루트에서 실행한다.

```bash
python3 load-test/fake-pg/server.py
```

앱이 이 서버를 부르게 하려면 앱을 띄울 때 결제사 주소 세 개를 바꾼다. `before.sh`가 이 값을 `run.sh`에 넘긴다.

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

`GET http://127.0.0.1:18090/__stats`가 받은 요청과 처리 결과를 돌려준다. 시나리오의 `after.sh`가 이 값을 DB와 대조한다.

| 항목 | 뜻 |
|---|---|
| `approve_calls` / `approve_succeeded` / `approve_succeeded_amount` | 승인 요청 수 / 승인한 수 / 승인한 금액 합 |
| `approve_repeated` | 이미 승인한 결제에 승인이 다시 온 수 |
| `cancel_calls` / `cancel_succeeded` / `cancel_succeeded_amount` | 취소 요청 수 / 취소한 수 / 취소한 금액 합 |
| `history_calls` | 이력 조회 수 |
| `faults` | 아래 장애 설정으로 정상 처리하지 않은 요청 수 |

기록은 메모리에만 있어 서버를 내리면 사라진다.

---

## 장애 넣기

엔드포인트(`APPROVE`·`CANCEL`·`HISTORY`)마다 환경 변수로 정한다. 기본값은 모두 장애 없음이다. 비율은 0~1이다.

| 환경 변수 | 뜻 |
|---|---|
| `FAKE_PG_<엔드포인트>_DELAY_MS` | 모든 요청에 더하는 지연 |
| `FAKE_PG_<엔드포인트>_ERROR_RATE` | 처리하지 않고 500으로 답하는 비율 |
| `FAKE_PG_<엔드포인트>_FAIL_RATE` · `FAKE_PG_<엔드포인트>_FAIL_CODE` | 처리하지 않고 실패 코드(기본 `Fail`)로 답하는 비율 |
| `FAKE_PG_<엔드포인트>_HANG_RATE` · `FAKE_PG_<엔드포인트>_HANG_MS` | 처리한 뒤 답하지 않고 붙잡는 비율과 시간(기본 70초). 우리 서버는 읽기 제한 시간에 끊겨 결과를 모르게 된다 |

`run.sh`의 `-e`로 주면 `before.sh`를 거쳐 가짜 결제사에 넘어간다. 예: 승인을 모두 3초씩 늦춘다.

```bash
load-test/run.sh payment-baseline -e FAKE_PG_APPROVE_DELAY_MS=3000
```

포트는 `FAKE_PG_PORT`(기본 18090)로 바꾼다.

---

## 처리 한계

맥(Apple M2 Pro)에서 승인 요청만 초당 1,200건 30초 보냈을 때 모두 성공했고 p99가 1.44ms였다. 결제 시나리오의 여유 확인 속도(승인 초당 200건)의 6배라, 장애를 넣지 않은 측정에서는 가짜 결제사가 병목이 되지 않는다. 지연을 넣으면 요청마다 스레드 하나가 그 시간 동안 붙잡힌다.
