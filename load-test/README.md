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
- Docker Desktop을 쓰면 설정에서 Resource Saver를 끈다. 켜져 있으면 Docker가 쉬다 깨어난 뒤 앱과 컨테이너 사이의 왕복이 두 배쯤 느려지고 Docker Desktop을 다시 시작할 때까지 그대로라, 같은 코드도 측정마다 처리 속도가 크게 달라진다

---

## 측정 절차

모든 시나리오가 이 절차를 따른다. 개발용 DB가 아니라 측정용 DB `commerce_loadtest`를 매번 새로 만들어 쓴다. `GET /products`가 상품을 전부 돌려주므로, 데이터가 쌓이면 회차끼리 비교할 수 없기 때문이다.

명령은 저장소 루트에서 실행한다. worktree에서 작업 중이어도 docker compose는 메인 체크아웃에서 실행한다. worktree에서 띄우면 데이터 폴더가 worktree 안에 새로 생겨 평소 데이터와 따로 논다.

### 1. 인프라 기동과 측정용 DB 초기화

```bash
docker compose -f docker-compose.local.yml up -d
docker compose -f load-test/docker-compose.yml up -d
set -a; source .env.local; set +a
docker exec commerce-mysql-local mysql -uroot -p"$MYSQL_ROOT_PASSWORD" \
  -e "DROP DATABASE IF EXISTS commerce_loadtest; CREATE DATABASE commerce_loadtest"
```

InfluxDB는 `localhost:18086`, Grafana는 `http://localhost:13000`(로그인 없이 보기 권한)이다.

### 2. 측정용 DB로 백엔드 실행

같은 셸에서 실행한다. Flyway가 스키마를 만든다.

`bootRun`이 아니라 jar로 띄운다. `bootRun`은 시작을 빠르게 하려고 JIT 최적화를 끄는 옵션(`-XX:TieredStopAtLevel=1`)을 붙이고 devtools를 함께 올려서, 오래 도는 측정에서 운영보다 느리게 나온다.

```bash
./gradlew bootJar
export JAVA_HOME=$(/usr/libexec/java_home -v 21)  # macOS. 다른 OS는 Java 21 경로로 맞춘다
LOCAL_DB_NAME=commerce_loadtest "$JAVA_HOME/bin/java" -jar build/libs/commerce-server-*.jar --spring.profiles.active=local
```

### 3. 시드 투입

앱이 뜬 뒤 다른 셸에서 실행한다. 조회용 상품 100개가 들어간다. 시나리오에 따로 넣을 시드가 있으면 이어서 넣는다(아래 시나리오별 절). 문자셋을 지정하지 않으면 클라이언트 기본값(latin1)으로 읽혀 한글 상품명이 깨진다.

```bash
set -a; source .env.local; set +a
docker exec -i commerce-mysql-local mysql -uroot -p"$MYSQL_ROOT_PASSWORD" --default-character-set=utf8mb4 commerce_loadtest < load-test/seed-products.sql
```

### 4. k6 실행

```bash
k6 run --out influxdb=http://localhost:18086/k6 load-test/scenarios/<시나리오 파일>
```

앱 주소가 `http://localhost:8080`이 아니면 `BASE_URL=<주소> k6 run ...`처럼 `BASE_URL`을 준다. 요약의 `dropped_iterations`가 0보다 크면 요청을 정해진 속도로 보내지 못한 것이다. 결과에 함께 적는다.

### 5. Grafana에서 결과 확인

`http://localhost:13000`에 접속하면 공식 k6 대시보드가 자동으로 뜬다. 실행 중이나 실행 뒤에 응답 시간·초당 요청 수·VU 추이를 시계열 그래프로 본다.

### 6. 종료

앱은 실행한 셸에서 Ctrl+C로 내린다.

```bash
docker compose -f load-test/docker-compose.yml down
docker compose -f docker-compose.local.yml down
```

---

## 디렉토리 구조

```
load-test/
├── README.md                              # 이 문서
├── docker-compose.yml                     # InfluxDB + Grafana
├── grafana/
│   ├── provisioning/
│   │   ├── datasources/influxdb.yml       # InfluxDB datasource 자동 등록
│   │   └── dashboards/dashboards.yml      # dashboard provider 설정
│   └── dashboards/
│       └── k6-load-testing-results.json   # Grafana 공식 #2587 대시보드
├── seed-products.sql                      # 모든 시나리오가 쓰는 조회용 상품 시드
├── seed-popular-order.sql                 # 인기 상품 주문 측정용 시드
├── verify-popular-order.sql               # 인기 상품 주문 측정 뒤 재고 대조
├── scenarios/                             # k6 시나리오 스크립트
│   ├── product-list.js
│   └── popular-product-order.js
└── results/                               # 측정 결과 기록 (YYYY-MM-DD-<scenario>.md)
```

---

## 트래픽 가정

측정은 아래 트래픽이 들어온다고 가정한다. 실제 트래픽 데이터가 없어 선착순 이벤트가 시작되는 순간 정도를 떠올려 정한 값이며, 데이터가 생기면 바꾼다.

| 요청 | 기준 | 여유 확인(2배) |
|---|---|---|
| 인기 상품 하나에 주문 | 초당 300건 | 초당 600건 |
| 상품 목록 조회 | 초당 1,000건 | 초당 2,000건 |

---

## 시나리오 목록

| 시나리오 | 파일 | 목적 | threshold |
|---|---|---|---|
| 상품 목록 조회 | `scenarios/product-list.js` | 트래픽 가정의 조회 속도(기준·여유 확인)에서 `GET /products` 응답 측정 | 200 밖의 응답 < 1% |
| 인기 상품 주문 | `scenarios/popular-product-order.js` | 트래픽 가정의 주문·조회 속도(기준·여유 확인)에서 인기 상품 하나에 주문이 몰릴 때 주문 응답과 상품 조회 측정. 측정 중에 품절이 나는 경우도 잰다 | 200·201(품절 측정은 재고 부족 409 포함) 밖의 응답 < 1%. 재고 대조는 `verify-popular-order.sql` |

---

## 상품 목록 조회 측정

측정 절차 3단계에서 `seed-products.sql`만 넣고, 4단계에서 `scenarios/product-list.js`를 실행한다.

| 구간 | 시간 | 요청 | 보는 metric |
|---|---|---|---|
| 워밍업 | 0~30초 | 조회 초당 50건 | 보지 않는다 |
| 기준 | 30초~1분 30초 | 조회 초당 1,000건 | `browse_base_duration` |
| 여유 확인 | 1분 30초~2분 30초 | 조회 초당 2,000건 | `browse_double_duration` |

---

## 인기 상품 주문 측정

측정 절차 3단계에서 `seed-products.sql` 다음에 `seed-popular-order.sql`을 넣고, 4단계에서 `scenarios/popular-product-order.js`를 실행한다. 이 시드는 워밍업 상품과 인기 상품(초기 재고는 파일 맨 위 `@initial_stock`)을 넣는다.

```bash
docker exec -i commerce-mysql-local mysql -uroot -p"$MYSQL_ROOT_PASSWORD" --default-character-set=utf8mb4 commerce_loadtest < load-test/seed-popular-order.sql
```

k6는 준비 단계에서 회원 1,000명을 가입시키고, 회원들이 돌아가며 주문한다. 기본은 재고를 품절되지 않게 넉넉히 둔다. 아래 구간을 차례로 돌고, 응답 시간은 구간별 metric으로 나뉘어 요약에 나온다.

| 구간 | 시간 | 요청 | 보는 metric |
|---|---|---|---|
| 워밍업 | 0~30초 | 조회 초당 50건, 워밍업 상품 주문 초당 5건 | 보지 않는다 |
| 기준 | 30초~1분 30초 | 인기 상품 주문 초당 300건 + 조회 초당 1,000건 | `order_base_duration`, `browse_base_duration` |
| 여유 확인 | 1분 30초~2분 30초 | 인기 상품 주문 초당 600건 + 조회 초당 2,000건 | `order_double_duration`, `browse_double_duration` |

조회 속도가 상품 목록 조회 측정과 같아서, 두 결과의 조회 응답 시간을 비교하면 주문 때문에 조회가 얼마나 느려졌는지 알 수 있다.

### 품절 측정

측정 중에 품절이 날 때를 재려면 초기 재고를 9,000으로 넣고 `SOLD_OUT=1`로 실행한다. 기준 구간 도중에 품절되고, 그 뒤 주문은 재고 부족 409(`STOCK-409`)를 받는다. 이 409는 정상 응답으로 세고, 응답 시간은 `sold_out_base_duration`·`sold_out_double_duration`에 따로 나온다.

```bash
{ echo "SET @initial_stock = 9000;"; cat load-test/seed-popular-order.sql; } | \
  docker exec -i commerce-mysql-local mysql -uroot -p"$MYSQL_ROOT_PASSWORD" --default-character-set=utf8mb4 commerce_loadtest
SOLD_OUT=1 k6 run --out influxdb=http://localhost:18086/k6 load-test/scenarios/popular-product-order.js
```

품절 전후를 나눠 보려면 InfluxDB에서 `sold_out_base_duration`의 첫 기록 시각으로 기준 구간을 자른다.

### 재고 대조

k6가 끝나면 바로, 시드를 넣은 셸에서 실행한다. 결제 안 된 주문은 60분 뒤 만료 배치가 재고를 되돌리므로 늦으면 대조가 어긋난다.

```bash
docker exec -i commerce-mysql-local mysql -uroot -p"$MYSQL_ROOT_PASSWORD" --default-character-set=utf8mb4 -t commerce_loadtest < load-test/verify-popular-order.sql
```

`sold_within_initial`·`remaining_not_negative`·`stock_balanced`가 모두 1이고 `not_init_orders`가 0이어야 한다. `success_orders`는 k6의 `order_success`와 같아야 한다. 품절 측정은 `success_orders`가 초기 재고와 같고 `remaining_stock`이 0이어야 한다.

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

---

## 시나리오 작성 규칙

- **하나의 스크립트 = 하나의 가설**: 한 시나리오가 한 가지 질문에 답하도록 설계
- **`group`으로 단계 묶기**: 다단계 플로우는 `group`으로 묶어 단계별 응답시간 분리
- **부하는 트래픽 가정에서**: 요청 속도는 "트래픽 가정" 절의 값으로 정한다. 어디서 무너지는지 찾는 한계 측정은 시나리오 목록에 그렇다고 밝힌다
- **think time(`sleep`)**: 현실적 트래픽 패턴을 위해 요청 간 sleep 포함
- **`thresholds` 명시**: 기능이 바뀌어도 지켜져야 하는 것(정합성, 비정상 응답 비율)을 `thresholds`로 둔다. 처음 재는 시나리오는 응답 시간을 판정하지 않고 기록하며, 응답 시간 기준은 그 결과를 근거로 다음 회차부터 둔다
- **`BASE_URL` 환경 변수**: 환경별로 override 가능하도록 `__ENV.BASE_URL` 사용
- **HTTP status check**: `check`로 응답 검증

---

## 환경 한계

- 본 환경의 측정 결과는 **로컬 머신 사양에 의존**한다. 절대 수치보다 **개선 전/후 상대 비교**에 활용한다.
- Grafana는 anonymous viewer가 활성화된 **로컬 전용** 설정이다. 운영 환경에 그대로 사용하지 않는다.
- 운영 환경 측정·모니터링 인프라·CI 자동 실행은 본 트랙의 범위 밖이다.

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
