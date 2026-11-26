#!/usr/bin/env bash
# 시나리오 하나를 처음부터 끝까지 잰다: 측정용 DB 초기화 → jar 실행 → 시드 → k6 → 대조 → 앱 종료.
# 사용법은 load-test/README.md의 "측정 절차"에 있다.
set -euo pipefail

usage() {
  cat <<'EOF'
사용: load-test/run.sh <시나리오> [옵션]

  <시나리오>            load-test/scenarios/ 아래 폴더 이름 (예: popular-product-order)

옵션:
  -e KEY=VALUE          k6와 시나리오 스크립트에 환경 변수로, 시드 SQL에 @KEY 변수로 함께 넘긴다. 여러 번 줄 수 있다.
                        시나리오 폴더의 defaults.env에 있는 값보다 앞선다
  --jar LABEL=PATH      잴 jar. 여러 번 주면 번갈아 잰다. 없으면 지금 코드로 bootJar를 만들어 잰다
  --rounds N            jar 목록을 N바퀴 돈다 (기본 1)
  --label PREFIX        회차 이름 앞부분 (기본: 날짜-시각-시나리오)
  --skip-rtt-check      Docker 왕복 시간 확인을 건너뛴다
EOF
}

LOAD_TEST_DIR=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$LOAD_TEST_DIR/.." && pwd)
MAIN_CHECKOUT=$(cd "$(git -C "$ROOT" rev-parse --git-common-dir)/.." && pwd)

BASE_URL=${BASE_URL:-http://localhost:8080}
INFLUX_URL=${INFLUX_URL:-http://localhost:18086}
MYSQL_CONTAINER=${MYSQL_CONTAINER:-commerce-mysql-local}
REDIS_PORT=${REDIS_PORT:-16379}
LOADTEST_DB=commerce_loadtest
# Docker Desktop Resource Saver가 가상 머신을 깨운 뒤에는 왕복이 약 0.15ms에서 0.29ms로 늘고 그대로 남는다.
RTT_LIMIT_US=${RTT_LIMIT_US:-220}

[ $# -ge 1 ] || { usage; exit 1; }
case "$1" in -h|--help) usage; exit 0 ;; esac
SCENARIO=$1; shift
SCENARIO_DIR="$LOAD_TEST_DIR/scenarios/$SCENARIO"
[ -f "$SCENARIO_DIR/scenario.js" ] || { echo "시나리오가 없다: $SCENARIO_DIR/scenario.js" >&2; exit 1; }

VARS=()
JARS=()
ROUNDS=1
LABEL_PREFIX="$(date +%Y%m%d-%H%M)-$SCENARIO"
CHECK_RTT=1
while [ $# -gt 0 ]; do
  case "$1" in
    -e)
      [[ "${2:-}" =~ ^[A-Z_][A-Z0-9_]*=[A-Za-z0-9_.:-]*$ ]] || { echo "-e 값은 KEY=VALUE (영문 대문자 키, 영숫자 값)" >&2; exit 1; }
      VARS+=("$2"); shift 2 ;;
    --jar)
      [[ "${2:-}" =~ ^[A-Za-z0-9_.-]+=.+$ ]] || { echo "--jar 값은 LABEL=PATH" >&2; exit 1; }
      JARS+=("$2"); shift 2 ;;
    --rounds) ROUNDS=$2; shift 2 ;;
    --label) LABEL_PREFIX=$2; shift 2 ;;
    --skip-rtt-check) CHECK_RTT=0; shift ;;
    -h|--help) usage; exit 0 ;;
    *) echo "모르는 옵션: $1" >&2; usage; exit 1 ;;
  esac
done

# 시나리오 기본값은 시나리오 폴더의 defaults.env에 KEY=VALUE로 둔다. 같은 키를 -e로 주면 그 값을 쓴다.
if [ -f "$SCENARIO_DIR/defaults.env" ]; then
  while IFS= read -r line; do
    [[ "$line" =~ ^[A-Z_][A-Z0-9_]*=[A-Za-z0-9_.:-]*$ ]] || continue
    given=0
    for v in ${VARS[@]+"${VARS[@]}"}; do
      [ "${v%%=*}" = "${line%%=*}" ] && given=1
    done
    [ "$given" = 1 ] || VARS+=("$line")
  done < "$SCENARIO_DIR/defaults.env"
fi

ENV_FILE="$ROOT/.env.local"
[ -f "$ENV_FILE" ] || ENV_FILE="$MAIN_CHECKOUT/.env.local"
[ -f "$ENV_FILE" ] || { echo ".env.local이 없다" >&2; exit 1; }
set -a; source "$ENV_FILE"; set +a

if [ -z "${JAVA_HOME:-}" ] && [ -x /usr/libexec/java_home ]; then
  JAVA_HOME=$(/usr/libexec/java_home -v 21)
fi
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"

mysql_exec() {
  docker exec -i -e MYSQL_PWD="$MYSQL_ROOT_PASSWORD" "$MYSQL_CONTAINER" \
    mysql -uroot --default-character-set=utf8mb4 "$@"
}

# 사전 확인
docker ps --format '{{.Names}}' | grep -qx "$MYSQL_CONTAINER" \
  || { echo "${MYSQL_CONTAINER}가 떠 있지 않다. docker-compose.local.yml을 먼저 올린다" >&2; exit 1; }
curl -sf -o /dev/null "$INFLUX_URL/ping" \
  || { echo "InfluxDB($INFLUX_URL)에 닿지 않는다. load-test/docker-compose.yml을 먼저 올린다" >&2; exit 1; }
if curl -s -o /dev/null "$BASE_URL"; then
  echo "${BASE_URL}에 이미 무언가 떠 있다. 측정할 앱만 띄우도록 먼저 내린다" >&2; exit 1
fi

measure_rtt_us() {
  python3 -I - "$REDIS_PORT" <<'EOF'
import socket, sys, time
s = socket.create_connection(('127.0.0.1', int(sys.argv[1])))
s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
n = 5000
t = time.perf_counter()
for _ in range(n):
    s.sendall(b'PING\r\n')
    s.recv(64)
print(round((time.perf_counter() - t) / n * 1e6))
EOF
}

RTT_US=-
if [ "$CHECK_RTT" = 1 ]; then
  RTT_US=$(measure_rtt_us)
  echo "Docker 왕복 시간: 평균 ${RTT_US}us (기준 ${RTT_LIMIT_US}us)"
  if [ "$RTT_US" -gt "$RTT_LIMIT_US" ]; then
    echo "왕복이 느리다. Docker Desktop의 Resource Saver를 끄고 Docker Desktop을 다시 시작한 뒤 잰다" >&2
    exit 1
  fi
fi

if [ ${#JARS[@]} -eq 0 ]; then
  (cd "$ROOT" && ./gradlew -q bootJar)
  JAR=$(ls "$ROOT"/build/libs/commerce-server-*.jar | grep -v -- '-plain' | head -1)
  JARS=("current=$JAR")
fi

# SOLD_OUT=1 → SET @SOLD_OUT = '1';
sql_vars() {
  local v
  for v in ${VARS[@]+"${VARS[@]}"}; do
    printf "SET @%s = '%s';\n" "${v%%=*}" "${v#*=}"
  done
}

k6_env_args() {
  local v
  for v in ${VARS[@]+"${VARS[@]}"}; do
    printf -- '-e\n%s\n' "$v"
  done
}

# 시나리오 스크립트에는 -e 값과 측정용 DB 정보를 환경 변수로 넘긴다.
hook_env() {
  env ${VARS[@]+"${VARS[@]}"} LOADTEST_DB=$LOADTEST_DB MYSQL_CONTAINER=$MYSQL_CONTAINER BASE_URL=$BASE_URL "$@"
}

APP_PID=
stop_app() {
  if [ -n "$APP_PID" ] && kill -0 "$APP_PID" 2>/dev/null; then
    kill "$APP_PID"
    wait "$APP_PID" 2>/dev/null || true
  fi
  APP_PID=
}
# 시나리오의 before.sh가 띄운 것(예: 가짜 결제사)이 중간에 멈춰도 남지 않게 한다.
HOOK_OUT=
stop_hooks() {
  if [ -n "$HOOK_OUT" ]; then
    "$SCENARIO_DIR/after.sh" "$HOOK_OUT" --abort > /dev/null 2>&1 || true
    HOOK_OUT=
  fi
}
on_exit() {
  local status=$?
  stop_app
  stop_hooks
  exit "$status"
}
trap on_exit EXIT
trap 'exit 130' INT TERM

run_once() {
  local label=$1 jar=$2
  local out="$LOAD_TEST_DIR/runs/$label"
  mkdir -p "$out"
  {
    echo "scenario=$SCENARIO"
    echo "jar=$jar"
    echo "vars=${VARS[*]-}"
    echo "rtt_us=$RTT_US"
  } > "$out/meta.txt"

  mysql_exec -e "DROP DATABASE IF EXISTS $LOADTEST_DB; CREATE DATABASE $LOADTEST_DB"

  # before.sh가 출력한 KEY=VALUE 줄은 앱 환경 변수로 넘긴다(예: 결제사 주소를 가짜 결제사로).
  # 실패하면 앱을 띄우지 않는다. 그대로 띄우면 예를 들어 진짜 결제사 주소로 부하가 나간다.
  local app_env=()
  if [ -x "$SCENARIO_DIR/before.sh" ]; then
    HOOK_OUT=$out
    if ! hook_env "$SCENARIO_DIR/before.sh" "$out" > "$out/before.env"; then
      echo "before.sh가 실패해 측정을 멈춘다: $out" >&2
      exit 1
    fi
    while IFS= read -r line; do
      [[ "$line" =~ ^[A-Z_][A-Z0-9_]*= ]] && app_env+=("$line")
    done < "$out/before.env"
  fi

  env ${app_env[@]+"${app_env[@]}"} LOCAL_DB_NAME=$LOADTEST_DB \
    "$JAVA" -jar "$jar" --spring.profiles.active=local > "$out/app.log" 2>&1 &
  APP_PID=$!
  local i
  for i in $(seq 1 90); do
    curl -sf -o /dev/null "$BASE_URL/products" && break
    kill -0 "$APP_PID" 2>/dev/null || { echo "앱이 뜨지 못했다: $out/app.log" >&2; exit 1; }
    sleep 2
  done
  curl -sf -o /dev/null "$BASE_URL/products" || { echo "앱이 3분 안에 응답하지 않는다: $out/app.log" >&2; exit 1; }

  mysql_exec "$LOADTEST_DB" < "$LOAD_TEST_DIR/seed/products.sql" > "$out/seed.txt"
  if [ -f "$SCENARIO_DIR/seed.sql" ]; then
    { sql_vars; cat "$SCENARIO_DIR/seed.sql"; } | mysql_exec "$LOADTEST_DB" >> "$out/seed.txt"
  fi

  echo "start=$(date '+%Y-%m-%dT%H:%M:%S%z')" >> "$out/meta.txt"
  local k6_exit=0
  local env_args=()
  while IFS= read -r line; do env_args+=("$line"); done < <(k6_env_args)
  BASE_URL=$BASE_URL k6 run --out "influxdb=$INFLUX_URL/k6" --tag "run=$label" \
    ${env_args[@]+"${env_args[@]}"} "$SCENARIO_DIR/scenario.js" > "$out/k6.txt" 2>&1 || k6_exit=$?
  echo "end=$(date '+%Y-%m-%dT%H:%M:%S%z')" >> "$out/meta.txt"
  echo "k6_exit=$k6_exit" >> "$out/meta.txt"

  # 결제 안 된 주문은 만료 배치가 재고를 되돌리므로 k6가 끝나자마자 대조한다.
  if [ -f "$SCENARIO_DIR/verify.sql" ]; then
    mysql_exec -t "$LOADTEST_DB" < "$SCENARIO_DIR/verify.sql" > "$out/verify.txt"
  fi

  # after.sh는 시나리오에 맞는 대조를 하고 before.sh가 띄운 것을 내린다. 대조가 틀리면 0이 아닌 값으로 끝난다.
  local after_exit=0
  if [ -n "$HOOK_OUT" ]; then
    hook_env "$SCENARIO_DIR/after.sh" "$out" > "$out/after.txt" 2>&1 || after_exit=$?
    HOOK_OUT=
    echo "after_exit=$after_exit" >> "$out/meta.txt"
  fi

  stop_app
  local errors
  errors=$(grep -c ' ERROR ' "$out/app.log" || true)
  echo "app_errors=$errors" >> "$out/meta.txt"
  tail -200 "$out/app.log" > "$out/app-tail.log"
  rm -f "$out/app.log"

  echo "[$(date +%T)] $label k6_exit=$k6_exit app_errors=$errors"
  if [ "$k6_exit" -ne 0 ] || [ "$after_exit" -ne 0 ]; then FAILED+=("$label"); fi
  if [ -f "$out/verify.txt" ]; then cat "$out/verify.txt"; fi
  if [ -f "$out/after.txt" ]; then cat "$out/after.txt"; fi
}

label_used() {
  [ -e "$LOAD_TEST_DIR/runs/$1" ] && return 0
  curl -sfG "$INFLUX_URL/query" --data-urlencode db=k6 \
    --data-urlencode "q=SELECT count(value) FROM http_reqs WHERE run='$1'" | grep -q '"series"'
}

# 같은 이름으로 다시 재면 InfluxDB에 옛 회차와 새 회차가 한 태그로 섞이므로, 시작 전에 모두 확인한다.
LABELS=()
RUN_JARS=()
for round in $(seq 1 "$ROUNDS"); do
  for entry in "${JARS[@]}"; do
    label="$LABEL_PREFIX-${entry%%=*}"
    [ "$ROUNDS" -gt 1 ] && label="$label-r$round"
    if label_used "$label"; then
      echo "회차 이름 ${label}을 이미 썼다. --label로 다른 이름을 준다" >&2
      exit 1
    fi
    LABELS+=("$label")
    RUN_JARS+=("${entry#*=}")
  done
done

# 한 회차의 k6가 실패해도 번갈아 재는 나머지 회차는 끝까지 돌리고, 끝에서 실패로 알린다.
FAILED=()
for i in "${!LABELS[@]}"; do
  run_once "${LABELS[$i]}" "${RUN_JARS[$i]}"
done

echo
echo "결과: $LOAD_TEST_DIR/runs/"
echo "구간 수치: python3 load-test/slice.py ${LABELS[*]}"
if [ ${#FAILED[@]} -gt 0 ]; then
  echo "실패한 회차(k6 threshold 미달이나 대조 불일치): ${FAILED[*]}. 각 회차의 k6.txt와 after.txt를 확인한다" >&2
  exit 1
fi
