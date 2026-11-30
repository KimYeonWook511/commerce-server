#!/usr/bin/env bash
# 측정 뒤 처리 중인 환불(READY·IN_PROGRESS·UNKNOWN)이 0건이 될 때까지 DB를 보며 기다린다.
# 그때 모든 환불이 SUCCEEDED면 걸린 시간을 출력하고 0으로, MANUAL_REVIEW가 있거나 상한을 넘으면 1로 끝난다.
# 판정은 refund_ledger.py가 한다.
# 사용: wait-refunds.sh [--limit-minutes N]. 기본 60분은 약 3,600건을 1분에 100건씩 보내는 발송 배치에
# 결과 불명 환불의 대사 유예를 더한 값이다. 0을 주면 기다리지 않고 한 번만 확인한다.
set -euo pipefail
FAKE_PG_DIR=$(cd "$(dirname "$0")" && pwd)
LIMIT_MINUTES=60
INTERVAL_SECONDS=5

while [ $# -gt 0 ]; do
  case $1 in
    --limit-minutes) LIMIT_MINUTES=$2; shift 2 ;;
    *) echo "사용: wait-refunds.sh [--limit-minutes N]" >&2; exit 2 ;;
  esac
done
[[ $LIMIT_MINUTES =~ ^[0-9]+$ ]] || { echo "--limit-minutes는 0 이상의 정수여야 한다: $LIMIT_MINUTES" >&2; exit 2; }

db_query() {
  docker exec -i -e MYSQL_PWD="$MYSQL_ROOT_PASSWORD" "$MYSQL_CONTAINER" mysql -uroot -N -B "$LOADTEST_DB"
}

started=$(date +%s)
while true; do
  elapsed=$(($(date +%s) - started))
  verdict=$(echo "SELECT status, COUNT(*) FROM tbl_refund GROUP BY status;" | db_query \
    | python3 -I "$FAKE_PG_DIR/refund_ledger.py" wait --elapsed "$elapsed" --limit $((LIMIT_MINUTES * 60)))
  case ${verdict%%$'\t'*} in
    passed) echo "${verdict#*$'\t'}"; exit 0 ;;
    failed) echo "${verdict#*$'\t'}"; exit 1 ;;
  esac
  sleep "$INTERVAL_SECONDS"
done
