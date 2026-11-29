#!/usr/bin/env bash
# 서버가 남은 요청을 다 처리할 때까지 기다린 뒤 가짜 결제사 기록과 DB를 대조하고 가짜 결제사를 내린다.
# 어긋나면 1로 끝난다.
# 사용: verify.sh <회차 폴더> [--abort]. 결제를 쓰는 시나리오의 after.sh가 부른다. --abort는 대조 없이 내리기만 한다.
set -euo pipefail
OUT=$1
PORT=${FAKE_PG_PORT:-18090}
PG="http://127.0.0.1:$PORT"
FAKE_PG_DIR=$(cd "$(dirname "$0")" && pwd)

stop_fake_pg() {
  if [ -f "$OUT/fake-pg.pid" ]; then
    kill "$(cat "$OUT/fake-pg.pid")" 2>/dev/null || true
    rm -f "$OUT/fake-pg.pid"
  fi
}

# 대조가 중간에 실패해도 가짜 결제사가 남지 않게 한다. 남으면 다음 회차의 start.sh가 포트 점유로 멈춘다.
trap stop_fake_pg EXIT

if [ "${2:-}" = "--abort" ]; then
  exit 0
fi

db_query() {
  docker exec -i -e MYSQL_PWD="$MYSQL_ROOT_PASSWORD" "$MYSQL_CONTAINER" mysql -uroot -N -B "$LOADTEST_DB"
}

# 장애를 넣었나: 가짜 결제사를 띄운 뒤 장애가 한 번이라도 켜졌으면 그렇다. 측정 끝에 정상으로 되돌려 놓아도
# 장애 동안 생긴 결과 불명 결제는 남으므로 지금 설정이 아니라 이 값을 본다.
# 장애를 넣으면 결과를 모르는 결제가 생기는 것이 정상이라 일부 대조를 판정하지 않는다.
FAULTY=$(curl -sf "$PG/__stats" | python3 -I -c 'import json, sys; print(int(json.load(sys.stdin)["faults_ever_on"]))')

# k6가 끝날 때 끊은 흐름의 요청도 서버에는 줄 서 있다가 계속 처리된다. 처리가 끝나기 전에 대조하면 가짜 결제사
# 기록과 DB가 서로 다른 순간을 보게 되므로, 둘 다 6초 동안 바뀌지 않을 때까지 기다린다. 장애를 넣었으면
# 결과를 모르는 결제를 대사 배치(1분마다, 승인을 부른 지 30초 지난 건)가 확정할 때까지도 기다린다.
snapshot() {
  curl -sf "$PG/__stats" | python3 -I -c \
    'import json, sys; d = json.load(sys.stdin); print(d["approve_calls"], d["cancel_calls"], d["history_calls"])'
  db_query <<'SQL'
SELECT COUNT(*) FROM tbl_order;
SELECT status, COUNT(*) FROM tbl_payment GROUP BY status ORDER BY status;
SELECT status, COUNT(*) FROM tbl_refund GROUP BY status ORDER BY status;
SQL
}
not_settled() {
  echo "SELECT COUNT(*) FROM tbl_payment WHERE status IN ('IN_PROGRESS', 'UNKNOWN');" | db_query
}
max_polls=60
[ "$FAULTY" = 1 ] && max_polls=120
previous=
unchanged=0
settled=0
for _ in $(seq 1 "$max_polls"); do
  current=$(snapshot | tr '\n' ' ')
  if [ "$current" = "$previous" ]; then
    unchanged=$((unchanged + 1))
  else
    unchanged=0
  fi
  previous=$current
  if [ "$unchanged" -ge 3 ] && { [ "$FAULTY" = 0 ] || [ "$(not_settled)" = 0 ]; }; then
    settled=1
    break
  fi
  sleep 2
done
if [ "$settled" = 0 ]; then
  echo "기다리는 시간이 지나도 서버 처리가 끝나지 않았다. 대조가 어긋날 수 있다"
fi

curl -sf "$PG/__stats" > "$OUT/fake-pg-stats.json"
curl -sf "$PG/__approved" > "$OUT/fake-pg-approved.json"
curl -sf "$PG/__cancels" > "$OUT/fake-pg-cancels.json"
echo "SELECT payment_key, status FROM tbl_payment;" | db_query > "$OUT/db-payments.tsv"
echo "SELECT refund_key, status FROM tbl_refund;" | db_query > "$OUT/db-refunds.tsv"
db_query > "$OUT/db-counts.tsv" <<'SQL'
SELECT 'orders_paid_twice', COUNT(*) FROM (
  SELECT order_id FROM tbl_payment WHERE status = 'SUCCEEDED' GROUP BY order_id HAVING COUNT(*) > 1
) t;
SELECT 'refund_requested_amount', COALESCE(SUM(amount), 0) FROM tbl_refund;
SELECT 'refund_succeeded_amount', COALESCE(SUM(amount), 0) FROM tbl_refund WHERE status = 'SUCCEEDED';
SELECT 'refund_not_settled', COUNT(*) FROM tbl_refund WHERE status <> 'SUCCEEDED';
SQL

python3 -I - "$OUT" "$FAULTY" "$FAKE_PG_DIR" <<'PY'
import collections, json, re, sys
out, faulty = sys.argv[1], sys.argv[2] == '1'
sys.path.insert(0, sys.argv[3])
from refund_ledger import reconcile
pg = json.load(open(f'{out}/fake-pg-stats.json'))
approved = set(json.load(open(f'{out}/fake-pg-approved.json')))
db = {k: int(v) for k, v in (line.rstrip('\n').split('\t') for line in open(f'{out}/db-counts.tsv'))}
payments = [line.rstrip('\n').split('\t') for line in open(f'{out}/db-payments.tsv') if line.strip()]
by_status = collections.Counter(status for _, status in payments)
succeeded = {key for key, status in payments if status == 'SUCCEEDED'}
closed = {key for key, status in payments if status in ('FAILED', 'REJECTED', 'EXPIRED')}
refunds = dict(line.rstrip('\n').split('\t') for line in open(f'{out}/db-refunds.tsv') if line.strip())
refund_ledger = reconcile(json.load(open(f'{out}/fake-pg-cancels.json')), refunds)
k6_text = open(f'{out}/k6.txt').read()

def k6_counter(name):
    m = re.search(rf'^\s*{name}\.*:\s*([0-9]+)', k6_text, re.M)
    return int(m.group(1)) if m else 0

def k6_interrupted():
    found = re.findall(r'([0-9]+) interrupted iterations', k6_text)
    return int(found[-1]) if found else 0

# 돈이 어긋나는 경우는 장애를 넣어도 0이어야 한다.
always = [
    ('결제가 두 번 성공한 주문 (0이어야 한다)', [db['orders_paid_twice'], 0]),
    ('결제사가 승인했는데 DB에서 실패·반려·만료로 끝난 결제 (0이어야 한다)', [len(approved & closed), 0]),
    ('DB에서 성공인데 결제사가 승인한 적 없는 결제 (0이어야 한다)', [len(succeeded - approved), 0]),
    ('한 환불에 결제사 취소가 두 번 이상 실행된 환불 (0이어야 한다)', [len(refund_ledger.cancelled_twice), 0]),
    ('DB에서 성공인데 결제사에 취소가 없는 환불 (0이어야 한다)', [len(refund_ledger.succeeded_without_cancel), 0]),
    ('결제사가 취소했는데 DB에서 성공이 아닌 환불 (0이어야 한다)', [len(refund_ledger.cancelled_not_succeeded), 0]),
]
# 장애가 없을 때만 맞아야 하는 것. 장애를 넣으면 결과를 모르는 결제·환불이 남을 수 있다.
normal = [
    ('결제 성공 수: DB = 가짜 결제사가 승인한 수', [len(succeeded), len(approved)]),
    ('결과를 모르는 결제 (0이어야 한다)', [by_status['IN_PROGRESS'] + by_status['UNKNOWN'], 0]),
    ('이미 승인된 결제에 다시 온 승인 (0이어야 한다)', [pg['approve_repeated'], 0]),
    ('환불 금액 합: DB에 열린 환불 = DB 성공 환불 = 가짜 결제사가 취소한 금액',
     [db['refund_requested_amount'], db['refund_succeeded_amount'], pg['cancel_succeeded_amount']]),
    ('성공으로 끝나지 않은 환불 (0이어야 한다)', [db['refund_not_settled'], 0]),
]

failed = False
print('| 대조 | 값 | 결과 |')
print('|---|---|---|')
for name, values in always + normal:
    ok = len(set(values)) == 1
    judged = not (faulty and (name, values) in normal)
    if judged:
        failed |= not ok
    result = ('일치' if ok else '불일치') if judged else ('일치' if ok else '참고(장애 설정이라 판정 안 함)')
    print(f"| {name} | {' / '.join(f'{v:,}' for v in values)} | {result} |")

print()
print('DB 결제 상태: ' + ', '.join(f'{s} {n:,}' for s, n in sorted(by_status.items())))
print(f"가짜 결제사: 승인 요청 {pg['approve_calls']:,}건, 승인 {pg['approve_succeeded']:,}건, "
      f"이력 조회 {pg['history_calls']:,}건, 장애로 처리한 요청 {pg['faults']:,}건")
for name, keys in [('취소가 두 번 이상 실행된 환불', refund_ledger.cancelled_twice),
                   ('결제사에 취소가 없는 성공 환불', refund_ledger.succeeded_without_cancel),
                   ('결제사가 취소했는데 성공이 아닌 환불', refund_ledger.cancelled_not_succeeded)]:
    if keys:
        print(f"{name}의 refund_key(앞 20건): {', '.join(map(str, keys[:20]))}")
# k6는 측정이 끝날 때 돌던 흐름을 끊는다. 끊긴 흐름의 요청도 서버는 처리하므로 k6 숫자는 판정에 쓰지 않는다.
print(f"참고(판정하지 않음): k6가 받은 승인 성공 {k6_counter('payment_approved'):,}건, "
      f"k6가 받은 환불 금액 {k6_counter('refund_amount'):,}원, 측정 끝에 끊긴 흐름 {k6_interrupted():,}개")
sys.exit(1 if failed else 0)
PY
