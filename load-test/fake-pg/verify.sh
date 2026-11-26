#!/usr/bin/env bash
# 서버가 남은 요청을 다 처리할 때까지 기다린 뒤 가짜 결제사 기록, DB, k6 결과를 대조하고 가짜 결제사를 내린다. 하나라도 어긋나면 1로 끝난다.
# 사용: verify.sh <회차 폴더> [--abort]. 결제를 쓰는 시나리오의 after.sh가 부른다. --abort는 대조 없이 내리기만 한다.
set -euo pipefail
OUT=$1
PORT=${FAKE_PG_PORT:-18090}

stop_fake_pg() {
  if [ -f "$OUT/fake-pg.pid" ]; then
    kill "$(cat "$OUT/fake-pg.pid")" 2>/dev/null || true
    rm -f "$OUT/fake-pg.pid"
  fi
}

# 대조가 중간에 실패해도 가짜 결제사가 남지 않게 한다. 남으면 다음 회차의 before.sh가 포트 점유로 멈춘다.
trap stop_fake_pg EXIT

if [ "${2:-}" = "--abort" ]; then
  exit 0
fi

db_query() {
  docker exec -i -e MYSQL_PWD="$MYSQL_ROOT_PASSWORD" "$MYSQL_CONTAINER" mysql -uroot -N -B "$LOADTEST_DB"
}

# k6가 끝날 때 끊은 흐름의 요청도 서버에는 줄 서 있다가 계속 처리된다. 그 처리가 끝나기 전에 대조하면
# 가짜 결제사 기록과 DB가 서로 다른 순간을 보게 되므로, 둘 다 6초 동안 바뀌지 않을 때까지 기다린다.
snapshot() {
  curl -sf "http://127.0.0.1:$PORT/__stats" | python3 -I -c \
    'import json, sys; d = json.load(sys.stdin); print(d["approve_calls"], d["cancel_calls"], d["history_calls"])'
  db_query <<'SQL'
SELECT COUNT(*) FROM tbl_order;
SELECT status, COUNT(*) FROM tbl_payment GROUP BY status ORDER BY status;
SELECT status, COUNT(*) FROM tbl_refund GROUP BY status ORDER BY status;
SQL
}
previous=
unchanged=0
for _ in $(seq 1 60); do
  current=$(snapshot | tr '\n' ' ')
  if [ "$current" = "$previous" ]; then
    unchanged=$((unchanged + 1))
    [ "$unchanged" -ge 3 ] && break
  else
    unchanged=0
  fi
  previous=$current
  sleep 2
done
if [ "$unchanged" -lt 3 ]; then
  echo "2분이 지나도 서버 처리가 멈추지 않았다. 대조가 어긋날 수 있다"
fi

curl -sf "http://127.0.0.1:$PORT/__stats" > "$OUT/fake-pg-stats.json"

db_query > "$OUT/db-counts.tsv" <<'SQL'
SELECT 'payment_succeeded', COUNT(*) FROM tbl_payment WHERE status = 'SUCCEEDED';
SELECT 'payment_not_settled', COUNT(*) FROM tbl_payment WHERE status IN ('IN_PROGRESS', 'UNKNOWN');
SELECT 'orders_paid_twice', COUNT(*) FROM (
  SELECT order_id FROM tbl_payment WHERE status = 'SUCCEEDED' GROUP BY order_id HAVING COUNT(*) > 1
) t;
SELECT 'refund_requested_amount', COALESCE(SUM(amount), 0) FROM tbl_refund;
SELECT 'refund_succeeded_amount', COALESCE(SUM(amount), 0) FROM tbl_refund WHERE status = 'SUCCEEDED';
SELECT 'refund_not_settled', COUNT(*) FROM tbl_refund WHERE status <> 'SUCCEEDED';
SQL

python3 -I - "$OUT" <<'PY'
import json, re, sys
out = sys.argv[1]
pg = json.load(open(f'{out}/fake-pg-stats.json'))
db = dict(line.rstrip('\n').split('\t') for line in open(f'{out}/db-counts.tsv'))
db = {k: int(v) for k, v in db.items()}
k6_text = open(f'{out}/k6.txt').read()

def k6_counter(name):
    m = re.search(rf'^\s*{name}\.*:\s*([0-9]+)', k6_text, re.M)
    return int(m.group(1)) if m else 0

def k6_interrupted():
    found = re.findall(r'([0-9]+) interrupted iterations', k6_text)
    return int(found[-1]) if found else 0

checks = [
    ('결제 성공 수: DB = 가짜 결제사가 승인한 수',
     [db['payment_succeeded'], pg['approve_succeeded']]),
    ('결과를 모르는 결제 (0이어야 한다)', [db['payment_not_settled'], 0]),
    ('결제가 두 번 성공한 주문 (0이어야 한다)', [db['orders_paid_twice'], 0]),
    ('이미 승인된 결제에 다시 온 승인 (0이어야 한다)', [pg['approve_repeated'], 0]),
    ('환불 금액 합: DB에 열린 환불 = DB 성공 환불 = 가짜 결제사가 취소한 금액',
     [db['refund_requested_amount'], db['refund_succeeded_amount'], pg['cancel_succeeded_amount']]),
    ('성공으로 끝나지 않은 환불 (0이어야 한다)', [db['refund_not_settled'], 0]),
]
failed = False
print('| 대조 | 값 | 결과 |')
print('|---|---|---|')
for name, values in checks:
    ok = len(set(values)) == 1
    failed |= not ok
    print(f"| {name} | {' / '.join(f'{v:,}' for v in values)} | {'일치' if ok else '불일치'} |")

# k6는 측정이 끝날 때 돌던 흐름을 끊는다. 끊긴 흐름의 요청도 서버는 처리하므로 k6 숫자는 판정에 쓰지 않는다.
print()
print(f"참고(판정하지 않음): k6가 받은 승인 성공 {k6_counter('payment_approved'):,}건, "
      f"k6가 받은 환불 금액 {k6_counter('refund_amount'):,}원, 측정 끝에 끊긴 흐름 {k6_interrupted():,}개")
sys.exit(1 if failed else 0)
PY
