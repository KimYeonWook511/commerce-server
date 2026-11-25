#!/usr/bin/env bash
# 가짜 결제사를 띄우고, 앱이 그쪽으로 결제사를 부르도록 결제사 주소를 KEY=VALUE로 출력한다.
# 사용: before.sh <회차 폴더>. run.sh가 부른다.
set -euo pipefail
OUT=$1
LOAD_TEST_DIR=$(cd "$(dirname "$0")/../.." && pwd)
PORT=${FAKE_PG_PORT:-18090}

if curl -s -o /dev/null "http://127.0.0.1:$PORT/__stats"; then
  echo "가짜 결제사 포트 ${PORT}에 이미 무언가 떠 있다" >&2
  exit 1
fi

# 회차마다 새로 띄워 앞 회차의 승인·취소 기록이 섞이지 않게 한다.
FAKE_PG_PORT=$PORT nohup python3 -I "$LOAD_TEST_DIR/fake-pg/server.py" > "$OUT/fake-pg.log" 2>&1 &
echo $! > "$OUT/fake-pg.pid"
for _ in $(seq 1 50); do
  curl -sf -o /dev/null "http://127.0.0.1:$PORT/__stats" && break
  sleep 0.1
done
curl -sf -o /dev/null "http://127.0.0.1:$PORT/__stats" || { echo "가짜 결제사가 뜨지 않았다: $OUT/fake-pg.log" >&2; exit 1; }

echo "LOCAL_NAVERPAY_APPROVAL_URL=http://127.0.0.1:$PORT/approve"
echo "LOCAL_NAVERPAY_CANCEL_URL=http://127.0.0.1:$PORT/cancel"
echo "LOCAL_NAVERPAY_PAYMENT_HISTORY_URL=http://127.0.0.1:$PORT/history/{paymentId}"
