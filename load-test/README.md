# 부하 테스트

k6로 이 백엔드의 주요 API에 부하를 주고 응답을 측정하는 환경과 시나리오다. 전체 계획은 Epic [#137](https://github.com/KimYeonWook511/commerce-server/issues/137)에, 도구를 고른 이유는 PR#141에 있다.

## 개요

- **도구**: k6 (부하 발생), InfluxDB 1.8 (메트릭 저장), Grafana 11.x (시각화)
- **환경**: 개발 머신 한 대에서 앱·DB·k6를 함께 띄운다. 운영 장비에서의 측정과 CI 자동 실행은 아직 없다
- **목적**: 주요 API의 기준 응답을 측정하고, 병목을 찾고, 코드를 바꾸기 전후를 비교해 개선을 확인한다

---

## 사전 준비

- k6: `brew install k6` (v0.50 이상 권장, 확인: `k6 version`)
- Java 21: 백엔드를 jar로 띄울 때 쓴다
- Python 3: 측정 전 Docker 왕복 시간 확인과 구간 수치 뽑기에 쓴다. 표준 라이브러리만 쓴다
- Docker Desktop을 쓰면 설정에서 Resource Saver를 끈다. 켜져 있으면 Docker가 쉬다 깨어난 뒤 앱과 컨테이너 사이의 왕복이 두 배쯤 느려지고 Docker Desktop을 다시 시작할 때까지 그대로라, 같은 코드도 측정마다 처리 속도가 크게 달라진다

---

## 측정 절차

### 1. 인프라 기동

worktree에서 작업 중이어도 docker compose는 worktree가 아닌 원래 저장소 폴더에서 실행한다. worktree에서 띄우면 DB 데이터 폴더가 worktree 안에 새로 생겨, 평소 쓰던 데이터와 다른 DB가 뜬다.

```bash
docker compose -f docker-compose.local.yml up -d
docker compose -f load-test/docker-compose.yml up -d
```

InfluxDB는 `localhost:18086`, Grafana는 `http://localhost:13000`(로그인 없이 보기 권한)이다.

### 2. 측정

`run.sh`가 시나리오 하나를 처음부터 끝까지 측정한다. 저장소 루트에서 실행한다. worktree 루트에서 실행하면 그 worktree의 코드로 jar를 만든다.

```bash
load-test/run.sh popular-product-order
```

측정 한 번을 회차라고 부른다. 한 회차에서 하는 일:

1. 시나리오 폴더에 `defaults.env`가 있으면 그 `KEY=VALUE`를 `-e` 기본값으로 쓴다. 같은 키를 `-e`로 주면 그 값을 쓴다
2. Docker 왕복 시간을 재고, 허용 상한(`RTT_LIMIT_US`, 기본 220us)보다 느리면 멈춘다. Resource Saver 때문에 느려진 상태에서 측정하지 않기 위해서다
3. 측정용 DB `commerce_loadtest`를 새로 만든다. `GET /products`는 조건에 맞는 상품을 모두 세고 정렬해 한 페이지를 고르므로, 데이터가 쌓이면 회차끼리 비교할 수 없기 때문이다
4. 시나리오 폴더에 `before.sh`가 있으면 실행한다. 측정에 필요한 것(예: 가짜 결제사)을 띄우고, 출력한 `KEY=VALUE` 줄을 앱 환경 변수로 넘긴다
5. jar를 측정용 DB로 띄우고 응답할 때까지 기다린다. Flyway가 스키마를 만든다
6. 공통 시드 `seed/products.sql`을 넣고, 시나리오 폴더에 `seed.sql`이 있으면 이어서 넣는다
7. k6를 실행해 결과를 InfluxDB에 `run=<회차 이름>` 태그로 보낸다
8. 시나리오 폴더에 `verify.sql`이 있으면 바로 대조한다
9. `before.sh`를 실행했으면 `after.sh`를 실행한다. 시나리오에 맞는 대조를 하고 `before.sh`가 띄운 것을 내린다. 대조가 어긋나면 그 회차는 실패다
10. 앱을 내리고 ERROR 로그 건수를 센다

회차마다 `load-test/runs/<회차 이름>/`에 k6 요약(`k6.txt`), 대조 결과(`verify.txt`·`after.txt`), 앱 로그 끝부분, 실행 정보(`meta.txt`)가 남는다. k6 threshold를 통과하지 못하거나 대조가 어긋난 회차가 있으면 `run.sh`는 나머지 회차를 마친 뒤 종료 코드 1로 끝난다. 이 폴더는 git에 올리지 않는다.

| 옵션 | 뜻 |
|---|---|
| `-e KEY=VALUE` | k6와 `before.sh`·`after.sh`에 환경 변수로, 시드 SQL에 `@KEY` 변수로 함께 넘긴다. 시나리오별 값은 각 시나리오 README에 있다 |
| `--jar LABEL=PATH` | 측정할 jar 파일과 그 이름(`LABEL`). 여러 번 주면 jar를 번갈아 측정한다. 주지 않으면 지금 코드로 `bootJar`를 만들어 측정한다 |
| `--rounds N` | jar 목록 전체를 N번 반복해 측정한다 |
| `--label PREFIX` | 회차 이름의 앞부분. 기본은 `날짜-시각-시나리오`이고 뒤에 jar 이름과 반복 번호가 붙는다 |
| `--skip-rtt-check` | Docker 왕복 시간 확인을 건너뛴다 |

앱 주소가 `http://localhost:8080`이 아니면 `BASE_URL`을 준다. `bootRun`이 아니라 jar로 띄우는 것은 `bootRun`이 시작을 빠르게 하려고 JIT 최적화를 끄는 옵션(`-XX:TieredStopAtLevel=1`)을 붙이고 devtools를 함께 올려, 오래 도는 측정에서 운영보다 느리게 나오기 때문이다.

개선 전후를 비교할 때는 두 jar를 번갈아 여러 번 측정한다(이유는 아래 "결과 기록 형식").

```bash
load-test/run.sh popular-product-order --jar before=/tmp/before.jar --jar after=build/libs/commerce-server-0.0.1-SNAPSHOT.jar --rounds 2
```

### 3. 구간 수치 뽑기

`slice.py`는 회차들의 응답 시간을 InfluxDB에서 구간별로 잘라 표로 뽑는다. 구간은 기준 구간의 앞 30초와 뒤 30초, 여유 확인 구간이다(구간은 "트래픽 가정" 절). 요청을 보낸 시각으로 구간을 나누고, 구간마다 건수·p50·p95·p99와 여유 확인 구간의 초당 처리 건수를 보여 준다. `run.sh`가 끝나면 회차 이름을 채운 `slice.py` 명령을 출력한다.

```bash
python3 load-test/slice.py <회차> [<회차> ...]
```

`--split-metric <metric>`을 주면 기준 구간을 30초 대신 그 metric 중 가장 먼저 보낸 요청의 시각에서 나눈다. 시계열 그래프는 Grafana(`http://localhost:13000`)의 k6 대시보드에서 본다.

### 4. 종료

```bash
docker compose -f load-test/docker-compose.yml down
docker compose -f docker-compose.local.yml down
```

---

## 디렉토리 구조

```
load-test/
├── README.md                    # 이 문서
├── run.sh                       # 측정 실행
├── slice.py                     # 구간 수치 뽑기
├── docker-compose.yml           # InfluxDB + Grafana
├── grafana/                     # datasource·대시보드 자동 등록
├── lib/                         # 여러 시나리오가 함께 쓰는 k6 코드
│   ├── common.js                # 정해진 속도로 요청을 보내는 설정, 상품 목록 조회, 정상이 아닌 응답 기록
│   ├── popular-order.js         # 인기 상품 주문 흐름(회원 가입, 주문, 품절 응답 판정)
│   ├── payment.js               # 결제 흐름(결제 시작 → 승인 → 주문 조회)과 그 앞뒤에 장바구니 담기·주문·취소를 붙인 흐름
│   └── pg-outage.js             # 결제사 장애 시나리오들의 구간·속도·장애 스위치·승인 응답 판정
├── seed/products.sql            # 모든 시나리오가 쓰는 조회용 상품 시드
├── fake-pg/                     # 가짜 결제사. start.sh로 띄우고 after-measure.sh가 환불을 기다리고 대조한 뒤 내린다
├── scenarios/<시나리오>/
│   ├── README.md                # 무엇을 측정하는지, 구간, 보는 metric, 시나리오별 옵션
│   ├── scenario.js
│   ├── defaults.env             # (있으면) 이 시나리오의 -e 기본값
│   ├── seed.sql                 # (있으면) 공통 시드 다음에 넣는 시드
│   ├── verify.sql               # (있으면) 측정 직후 DB 대조
│   └── before.sh·after.sh       # (있으면) 앱을 띄우기 전 준비, 측정 뒤 대조와 정리
├── results/                     # 측정 결과 기록 (YYYY-MM-DD-<scenario>.md)
└── runs/                        # run.sh 회차별 산출물 (git 제외)
```

조회용 상품 시드를 한 곳에 두는 것은 상품 목록 조회와 인기 상품 주문 시나리오가 같은 상품 데이터와 같은 조회 속도를 쓰게 하기 위해서다. 인기 상품 주문 측정의 조회 응답 시간을 상품 목록 조회 측정과 비교해, 주문 때문에 조회가 얼마나 느려졌는지 본다. 조회 metric 이름(`browse_base_duration` 등)도 `lib/common.js` 한 곳에서 정한다.

---

## 트래픽 가정

측정은 아래 트래픽이 들어온다고 가정한다. 실제 트래픽 데이터가 없어 정한 값이며, 데이터가 생기면 바꾼다. 결제까지 마치는 주문은 국내 대형 패션 플랫폼(무신사)의 공개 수치에서 끌어냈고, 나머지 둘은 선착순 이벤트가 시작되는 순간을 떠올려 정했다. 기준은 예상하는 가장 많은 트래픽(행사가 시작되는 순간)이고, 여유 확인은 그 2배가 들어와도 버티는지 보는 값이다. 시나리오는 두 값을 차례로 1분씩 보낸다(기준 구간, 여유 확인 구간).

| 요청 | 기준 | 여유 확인(2배) |
|---|---|---|
| 인기 상품 하나에 주문 요청 | 초당 300건 | 초당 600건 |
| 상품 목록 조회 | 초당 1,000건 | 초당 2,000건 |
| 결제까지 마치는 주문 (상품 여럿에 나뉨) | 초당 100건 | 초당 200건 |

- **결제까지 마치는 주문**: 무신사의 2024년 거래액 4.5조 원을 주문 하나 5만~10만 원으로 나누면 평소 초당 약 1.5~3건이다. 2026년 겨울 블랙프라이데이는 43시간 동안 1,000억 원어치가 팔려 초당 약 6~13건이었고, 행사 시작 순간에는 트래픽이 평소의 10배 넘게 몰린다고 한다. 블랙프라이데이 평균에 10배를 곱해 넉넉히 잡은 초당 100건을 행사 시작 순간으로 둔다. 시나리오는 주문 직후 바로 승인까지 보내므로, 결제창에서 인증하는 시간만큼 승인이 흩어지는 실제보다 승인이 촘촘하게 몰린다.
- **인기 상품 하나에 주문 요청**: 성공한 주문이 아니라 누른 횟수다. 선착순 한정판처럼 많은 회원이 동시에 누르고 대부분 품절 응답을 받는 순간을 떠올린 값이다.

---

## 시나리오 목록

| 시나리오 | 목적 | threshold |
|---|---|---|
| [상품 목록 조회](scenarios/product-list/README.md) | 트래픽 가정의 조회 속도(기준·여유 확인)에서 `GET /products` 응답 측정 | 200이 아닌 응답 < 1% |
| [인기 상품 주문](scenarios/popular-product-order/README.md) | 트래픽 가정의 주문·조회 속도(기준·여유 확인)에서 인기 상품 하나에 주문이 몰릴 때 주문 응답과 상품 조회 측정. 측정 중에 품절이 나는 경우도 측정한다 | 200·201(품절 측정은 재고 부족 409 포함)이 아닌 응답 < 1%. 재고 대조는 `verify.sql` |
| [결제 흐름 기준](scenarios/payment-baseline/README.md) | 가짜 결제사가 정상으로 답할 때, 장바구니 담기부터 승인·주문 조회·일부 취소까지 결제를 마치는 주문 흐름의 단계별 응답 측정. 개선 전후 비교의 기준 | 정상이 아닌 응답 < 1%. 결제·환불 대조는 `after.sh` |
| [인기 상품 주문 + 결제](scenarios/popular-product-payment/README.md) | 인기 상품 주문(품절 모드)과 같은 행사 상황에서 주문에 성공한 회원이 곧바로 결제까지 갈 때의 응답 측정. 결제사가 느릴 때도 측정한다 | 200·201·재고 부족 409가 아닌 응답 < 1%. 재고 대조는 `verify.sql`, 결제 대조는 `after.sh` |
| [결제사 승인 장애](scenarios/payment-pg-outage/README.md) | 결제사가 3분 동안 승인에 답하지 않을 때 결제와 무관한 API(장바구니 담기·주문·주문 조회·상품 목록 조회)의 응답과 회복 뒤 승인 성공 측정. 속도는 트래픽 가정이 아니라 결제 초당 20건인 큰 쇼핑몰의 점심 시간대다 | 정상·장애 중 예상한 승인 응답(503·결과 불명 409)이 아닌 응답 < 1%. 결제 대조는 `after.sh` |
| [결제사 승인·취소 장애 중 취소 몰림](scenarios/order-cancel-pg-outage/README.md) | 결제사가 3분 동안 승인·취소에 답하지 않는 사이 측정 전에 결제를 마친 주문의 취소가 초당 20건 몰릴 때 결제와 무관한 API의 응답, 장애 중 취소 응답, 측정 뒤 미뤄 둔 환불이 모두 나가는지 측정. 흐름·조회 속도는 결제사 승인 장애와 같고, 취소 비율은 실제(결제 10건에 취소 1건)가 아니라 취소가 몰린 경우다 | 정상·장애 중 예상한 승인 응답과 취소 응답이 아닌 응답 < 1%. 환불 기다리기와 결제·환불 대조는 `after.sh` |

---

## 결과 기록 형식

측정 결과는 `results/YYYY-MM-DD-<scenario>.md`로 작성한다. 포함 항목:

- 측정 환경 (k6 버전, 백엔드·DB 사양, 상품 데이터 개수)
- 어느 트래픽 가정(기준·여유 확인)으로 측정했는지. 한계를 찾는 측정이면 그렇다고 적는다
- k6 설정 (가상 사용자 수, 구간 길이, threshold)
- 측정 결과 (p50, p95, p99, 초당 처리 건수, 정상이 아닌 응답 비율, 총 요청 수)
- threshold 통과 여부
- 관찰 사항 (응답 시간 분포의 특징, 병목 후보)
- (선택) Grafana 스크린샷 경로

응답 시간은 머신 상태에 따라 크게 달라진다. 처리 속도가 들어오는 요청 수보다 조금만 낮아도 줄이 쌓여 응답이 ms에서 수 초로 뛰기 때문이다. 그래서 비교는 같은 시간대에 번갈아 측정한 회차끼리만 하고, 다른 날 결과와 절대 수치를 비교하지 않는다.

처리 속도가 들어오는 요청 수를 못 따라가는 구간(예: 여유 확인 구간에서 초당 600건이 들어오는데 550건만 처리)에서는 p95를 비교에 쓰지 않는다. 줄이 계속 늘어 구간을 오래 돌릴수록 p95가 커지므로 코드의 성질이 아니다. 이 구간은 초당 처리 건수로 비교한다.

2026-11-25까지의 결과 문서는 폴더를 시나리오별로 나누기 전 경로(`scenarios/<시나리오>.js`, `seed-products.sql` 등)를 가리킨다.

---

## 시나리오 작성 규칙

- **시나리오 하나 = 폴더 하나**: `scenarios/<이름>/`에 `scenario.js`와 README를 두고, 그 시나리오만 쓰는 시드·대조 SQL을 같은 폴더에 둔다. 여러 시나리오가 함께 쓰는 k6 코드는 `lib/`로, 가짜 결제사를 다루는 스크립트는 `fake-pg/`로 뺀다. 다른 시나리오와 같은 시드·대조 SQL을 쓰면 복사하지 않고 그 파일을 가리키는 링크를 둔다(`popular-product-payment`의 `seed.sql`·`verify.sql`). 복사본은 한쪽만 고치면 두 측정을 비교할 수 없게 된다
- **이름에는 부르는 API 흐름과 확인하려는 것을 모두 넣는다**: 같은 API 흐름을 쓰는 시나리오가 여럿이어도 이름만 보고 구분하기 위해서다. 이름 안에서 둘의 순서는 정하지 않는다.

  | 이름 | 부르는 API 흐름 | 확인하려는 것 |
  |---|---|---|
  | `product-list` | 상품 목록 조회 | 트래픽 가정의 조회 속도에서의 응답 |
  | `popular-product-order` | 주문 | 인기 상품 하나에 주문이 몰릴 때의 응답 |
  | `payment-baseline` | 장바구니 담기 → 주문 → 결제 시작 → 승인 → 주문 조회 → 취소 | 결제사가 정상일 때의 응답. 개선 전후 비교의 기준 |
  | `popular-product-payment` | 주문 → 결제 시작 → 승인 → 주문 조회 | 인기 상품 오픈 직후 결제까지 몰릴 때의 응답 |
  | `payment-pg-outage` | 장바구니 담기 → 주문 → 결제 시작 → 승인 → 주문 조회 → 취소, 상품 목록 조회 | 결제사가 승인에 답하지 않을 때 결제와 무관한 API의 응답 |
  | `order-cancel-pg-outage` | `payment-pg-outage`의 흐름과 조회, 결제 완료 주문 취소 | 결제사가 승인·취소에 답하지 않는 사이 취소가 몰릴 때 결제와 무관한 API의 응답 |

- **조건만 바꿀 때는 옵션, 확인하려는 것이 바뀌면 새 시나리오**: 결제사 지연 시간처럼 확인하려는 것은 같고 값만 바꿔 볼 때는 새 시나리오를 만들지 않고 `-e` 옵션으로 준다. 함께 보내는 요청이나 결과에서 보는 metric이 달라지면 새 시나리오를 만든다
- **시나리오 하나 = 질문 하나**: 한 시나리오는 한 가지 질문(예: 인기 상품 하나에 주문이 몰리면 응답이 어떻게 되는가)에 답하게 만든다
- **단계별 응답 시간은 metric을 나눠 기록한다**: 여러 API를 차례로 부르는 시나리오는 단계마다 metric을 따로 둔다(예: `payment-baseline`의 `payment_approve_base_duration`)
- **부하는 트래픽 가정에서**: 요청 속도는 "트래픽 가정" 절의 값으로 정한다. 어디서 무너지는지 찾는 한계 측정은 시나리오 목록에 그렇다고 밝힌다
- **구간 metric 이름**: 기준·여유 확인 구간의 응답 시간은 `<무엇>_base_duration`·`<무엇>_double_duration`으로 기록한다. `slice.py`가 이 이름으로 구간을 찾는다
- **요청 사이에 `sleep`을 넣지 않는다**: 요청 속도는 `constant-arrival-rate`가 정하므로, `sleep`은 속도를 바꾸지 못하고 동시에 필요한 가상 사용자 수만 늘린다
- **`thresholds` 명시**: 기능이 바뀌어도 지켜져야 하는 것(정합성, 비정상 응답 비율)을 `thresholds`로 둔다. 처음 재는 시나리오는 응답 시간을 판정하지 않고 기록하며, 응답 시간 기준은 그 결과를 근거로 다음 회차부터 둔다
- **앱 주소는 `BASE_URL`로 받는다**: 다른 주소의 앱을 측정할 수 있도록 `lib/common.js`의 `BASE_URL`을 쓴다
- **정상 응답 여부는 `unexpected_responses`로 판정한다**: 정상이 아닌 응답을 `lib/common.js`의 `unexpected_responses`에 기록하고, threshold로 그 비율이 1% 미만인지 본다

---

## 환경 한계

- 측정 결과는 측정한 머신의 사양에 따라 달라진다. 절대 수치보다 개선 전후 비교에 쓴다.
- Grafana는 로그인 없이 누구나 볼 수 있게 설정했다. 개발 머신 전용이며 운영 환경에 그대로 쓰지 않는다.
- `run.sh`는 앱과 측정용 DB를 실행한 머신에서 띄운다. 운영 장비에서 측정할 때 붙일 것은 #392에 남겼다.
- CI에서 자동으로 측정하지 않는다.

---

## 트러블슈팅

### Grafana 기동 시 권한 에러

bind mount(`./grafana-data-local`)는 컨테이너 Grafana UID(472)와 호스트 UID가 달라 첫 기동 시 권한 에러가 발생할 수 있다. 발생 시:

```bash
sudo chown -R 472:472 load-test/grafana-data-local
```

또는 `docker-compose.yml`의 bind mount를 named volume으로 전환한다.

### k6 InfluxDB output 경고

k6에 들어 있는 InfluxDB v1 출력 기능은 지금 쓸 수 있다. k6가 이 기능을 없애면 `xk6-output-influxdb` 확장으로 바꾼다.

### BASE_URL 도달 불가

- 호스트에서 k6 실행: `localhost:8080` 기본값 사용
- Docker 컨테이너에서 k6 실행: `host.docker.internal:8080` (Mac/Windows) 또는 호스트 IP (Linux)

---

## 참고

- Epic: [#137](https://github.com/KimYeonWook511/commerce-server/issues/137)
- 도구 선택 결정: 부하 테스트 도구로 k6 + InfluxDB + Grafana 채택 (→ PR#141)
- k6 문서: <https://grafana.com/docs/k6/latest/>
- Grafana 공식 k6 대시보드: <https://grafana.com/grafana/dashboards/2587-k6-load-testing-results/>
