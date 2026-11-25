# 부하 테스트

이커머스 백엔드 주요 API에 대한 k6 기반 부하 테스트 환경 및 시나리오. Epic [#137](https://github.com/KimYeonWook511/commerce-server/issues/137) 및 부하 테스트 도구 선택 결정(→ PR#141) 참조.

## 개요

- **도구**: k6 (부하 발생), InfluxDB 1.8 (메트릭 저장), Grafana 11.x (시각화)
- **환경**: 로컬 (운영 환경 측정·CI 통합은 별도 트랙)
- **목적**: 주요 API의 baseline 측정, 병목 분석, before/after 비교를 통한 개선 검증

---

## 사전 준비

- k6: `brew install k6` (v0.50 이상 권장, 확인: `k6 version`)
- Java 21: 백엔드를 jar로 띄울 때 쓴다
- Python 3: 측정 전 Docker 왕복 시간 확인과 구간 수치 뽑기에 쓴다. 표준 라이브러리만 쓴다
- Docker Desktop을 쓰면 설정에서 Resource Saver를 끈다. 켜져 있으면 Docker가 쉬다 깨어난 뒤 앱과 컨테이너 사이의 왕복이 두 배쯤 느려지고 Docker Desktop을 다시 시작할 때까지 그대로라, 같은 코드도 측정마다 처리 속도가 크게 달라진다

---

## 측정 절차

### 1. 인프라 기동

worktree에서 작업 중이어도 docker compose는 메인 체크아웃에서 실행한다. worktree에서 띄우면 데이터 폴더가 worktree 안에 새로 생겨 평소 데이터와 따로 논다.

```bash
docker compose -f docker-compose.local.yml up -d
docker compose -f load-test/docker-compose.yml up -d
```

InfluxDB는 `localhost:18086`, Grafana는 `http://localhost:13000`(로그인 없이 보기 권한)이다.

### 2. 측정

`run.sh`가 시나리오 하나를 처음부터 끝까지 잰다. 저장소 루트에서 실행한다. worktree 루트에서 실행하면 그 worktree의 코드로 jar를 만든다.

```bash
load-test/run.sh popular-product-order
```

한 회차에서 하는 일:

1. Docker 왕복 시간을 재고, 기준(`RTT_LIMIT_US`, 기본 220us)보다 느리면 멈춘다. Resource Saver 때문에 느려진 상태를 걸러 낸다
2. 측정용 DB `commerce_loadtest`를 새로 만든다. `GET /products`가 상품을 전부 돌려주므로, 데이터가 쌓이면 회차끼리 비교할 수 없기 때문이다
3. jar를 측정용 DB로 띄우고 응답할 때까지 기다린다. Flyway가 스키마를 만든다
4. 공통 시드 `seed/products.sql`을 넣고, 시나리오 폴더에 `seed.sql`이 있으면 이어서 넣는다
5. k6를 실행해 결과를 InfluxDB에 `run=<회차 이름>` 태그로 보낸다
6. 시나리오 폴더에 `verify.sql`이 있으면 바로 대조한다
7. 앱을 내리고 ERROR 로그 건수를 센다

회차마다 `load-test/runs/<회차 이름>/`에 k6 요약(`k6.txt`), 대조 결과(`verify.txt`), 앱 로그 끝부분, 실행 정보(`meta.txt`)가 남는다. 이 폴더는 git에 올리지 않는다.

| 옵션 | 뜻 |
|---|---|
| `-e KEY=VALUE` | k6에 환경 변수로, 시드 SQL에 `@KEY` 변수로 함께 넘긴다. 시나리오별 값은 각 시나리오 README에 있다 |
| `--jar LABEL=PATH` | 잴 jar. 여러 번 주면 번갈아 잰다. 없으면 지금 코드로 `bootJar`를 만들어 잰다 |
| `--rounds N` | jar 목록을 N바퀴 돈다 |
| `--label PREFIX` | 회차 이름 앞부분. 기본은 `날짜-시각-시나리오`이고 뒤에 jar 라벨과 바퀴 번호가 붙는다 |
| `--skip-rtt-check` | Docker 왕복 시간 확인을 건너뛴다 |

앱 주소가 `http://localhost:8080`이 아니면 `BASE_URL`을 준다. `bootRun`이 아니라 jar로 띄우는 것은 `bootRun`이 시작을 빠르게 하려고 JIT 최적화를 끄는 옵션(`-XX:TieredStopAtLevel=1`)을 붙이고 devtools를 함께 올려, 오래 도는 측정에서 운영보다 느리게 나오기 때문이다.

개선 전후를 비교할 때는 두 jar를 번갈아 여러 바퀴 잰다(이유는 아래 "결과 기록 형식").

```bash
load-test/run.sh popular-product-order --jar before=/tmp/before.jar --jar after=build/libs/commerce-server-0.0.1-SNAPSHOT.jar --rounds 2
```

### 3. 구간 수치 뽑기

`slice.py`가 회차들의 응답 시간을 InfluxDB에서 구간(기준 앞 30초·뒤 30초, 여유 확인)별로 요청을 보낸 시각에 따라 잘라 건수·p50·p95·p99와 여유 확인 구간의 초당 처리 건수를 표로 뽑는다. `run.sh`가 끝나며 회차 이름을 넣은 명령을 보여 준다.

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
├── lib/common.js                # 시나리오 공통 k6 코드: 도착률 설정, 상품 목록 조회, 비정상 응답 판정·로그
├── seed/products.sql            # 모든 시나리오가 쓰는 조회용 상품 시드
├── scenarios/<시나리오>/
│   ├── README.md                # 무엇을 재는지, 구간, 보는 metric, 시나리오별 옵션
│   ├── scenario.js
│   ├── seed.sql                 # (있으면) 공통 시드 다음에 넣는 시드
│   └── verify.sql               # (있으면) 측정 직후 대조
├── results/                     # 측정 결과 기록 (YYYY-MM-DD-<scenario>.md)
└── runs/                        # run.sh 회차별 산출물 (git 제외)
```

조회용 상품 시드를 한 곳에 두는 것은 두 시나리오가 같은 상품 데이터와 같은 조회 속도를 쓰게 하기 위해서다. 인기 상품 주문 측정의 조회 응답 시간을 상품 목록 조회 측정과 비교해, 주문 때문에 조회가 얼마나 느려졌는지 본다. 조회 metric 이름(`browse_base_duration` 등)도 `lib/common.js` 한 곳에서 정한다.

---

## 트래픽 가정

측정은 아래 트래픽이 들어온다고 가정한다. 실제 트래픽 데이터가 없어 선착순 이벤트가 시작되는 순간 정도를 떠올려 정한 값이며, 데이터가 생기면 바꾼다.

| 요청 | 기준 | 여유 확인(2배) |
|---|---|---|
| 인기 상품 하나에 주문 | 초당 300건 | 초당 600건 |
| 상품 목록 조회 | 초당 1,000건 | 초당 2,000건 |

---

## 시나리오 목록

| 시나리오 | 목적 | threshold |
|---|---|---|
| [상품 목록 조회](scenarios/product-list/README.md) | 트래픽 가정의 조회 속도(기준·여유 확인)에서 `GET /products` 응답 측정 | 200 밖의 응답 < 1% |
| [인기 상품 주문](scenarios/popular-product-order/README.md) | 트래픽 가정의 주문·조회 속도(기준·여유 확인)에서 인기 상품 하나에 주문이 몰릴 때 주문 응답과 상품 조회 측정. 측정 중에 품절이 나는 경우도 잰다 | 200·201(품절 측정은 재고 부족 409 포함) 밖의 응답 < 1%. 재고 대조는 `verify.sql` |

---

## 결과 기록 형식

측정 결과는 `results/YYYY-MM-DD-<scenario>.md`로 작성한다. 포함 항목:

- 측정 환경 (k6 버전, 백엔드·DB 사양, 상품 데이터 개수)
- 어느 트래픽 가정(기준·여유 확인)으로 쟀는지. 한계를 찾는 측정이면 그렇다고 적는다
- 설정 (vus, duration, thresholds)
- 측정 결과 (p50, p95, p99, TPS, 에러율, 총 요청 수)
- threshold 통과 여부
- 관찰 사항 (응답시간 분포 특징, 병목 후보)
- (선택) Grafana 스크린샷 경로

응답 시간은 머신 상태에 따라 크게 달라진다. 처리 속도가 들어오는 요청 수보다 조금만 낮아도 줄이 쌓여 응답이 ms에서 수 초로 뛰기 때문이다. 그래서 비교는 같은 때 번갈아 잰 회차끼리만 하고, 다른 날 결과와는 절대 수치를 비교하지 않는다.

2026-11-25까지의 결과 문서는 폴더를 시나리오별로 나누기 전 경로(`scenarios/<시나리오>.js`, `seed-products.sql` 등)를 가리킨다.

---

## 시나리오 작성 규칙

- **시나리오 하나 = 폴더 하나**: `scenarios/<이름>/`에 `scenario.js`와 README를 두고, 그 시나리오만 쓰는 시드·대조 SQL을 같은 폴더에 둔다. 여러 시나리오가 함께 쓰는 k6 코드는 `lib/`로 뺀다
- **하나의 스크립트 = 하나의 가설**: 한 시나리오가 한 가지 질문에 답하도록 설계
- **`group`으로 단계 묶기**: 다단계 플로우는 `group`으로 묶어 단계별 응답시간 분리
- **부하는 트래픽 가정에서**: 요청 속도는 "트래픽 가정" 절의 값으로 정한다. 어디서 무너지는지 찾는 한계 측정은 시나리오 목록에 그렇다고 밝힌다
- **구간 metric 이름**: 기준·여유 확인 구간의 응답 시간은 `<무엇>_base_duration`·`<무엇>_double_duration`으로 기록한다. `slice.py`가 이 이름으로 구간을 찾는다
- **think time(`sleep`)**: 현실적 트래픽 패턴을 위해 요청 간 sleep 포함
- **`thresholds` 명시**: 기능이 바뀌어도 지켜져야 하는 것(정합성, 비정상 응답 비율)을 `thresholds`로 둔다. 처음 재는 시나리오는 응답 시간을 판정하지 않고 기록하며, 응답 시간 기준은 그 결과를 근거로 다음 회차부터 둔다
- **`BASE_URL` 환경 변수**: 환경별로 override 가능하도록 `lib/common.js`의 `BASE_URL`을 쓴다
- **HTTP status check**: `check`로 응답 검증

---

## 환경 한계

- 본 환경의 측정 결과는 **로컬 머신 사양에 의존**한다. 절대 수치보다 **개선 전/후 상대 비교**에 활용한다.
- Grafana는 anonymous viewer가 활성화된 **로컬 전용** 설정이다. 운영 환경에 그대로 사용하지 않는다.
- `run.sh`는 앱과 측정용 DB를 이 머신에서 띄운다. 운영 장비에서 재는 방법은 #392·#393에 남겼다.
- CI 자동 실행은 본 트랙의 범위 밖이다.

---

## 트러블슈팅

### Grafana 기동 시 권한 에러

bind mount(`./grafana-data-local`)는 컨테이너 Grafana UID(472)와 호스트 UID가 달라 첫 기동 시 권한 에러가 발생할 수 있다. 발생 시:

```bash
sudo chown -R 472:472 load-test/grafana-data-local
```

또는 `docker-compose.yml`의 bind mount를 named volume으로 전환한다.

### k6 InfluxDB output 경고

k6 native InfluxDB v1 output은 현재 유효하다. 향후 deprecation 시 `xk6-output-influxdb` extension으로 전환한다.

### BASE_URL 도달 불가

- 호스트에서 k6 실행: `localhost:8080` 기본값 사용
- Docker 컨테이너에서 k6 실행: `host.docker.internal:8080` (Mac/Windows) 또는 호스트 IP (Linux)

---

## 참고

- Epic: [#137](https://github.com/KimYeonWook511/commerce-server/issues/137)
- 도구 선택 결정: 부하 테스트 도구로 k6 + InfluxDB + Grafana 채택 (→ PR#141)
- k6 문서: <https://grafana.com/docs/k6/latest/>
- Grafana 공식 k6 대시보드: <https://grafana.com/grafana/dashboards/2587-k6-load-testing-results/>
