#!/usr/bin/env bash
# 측정 뒤 처리 중인 환불이 0건이 될 때까지 기다리고, 결제·환불을 대조한 뒤 모든 환불이 SUCCEEDED인지 한 번 더 확인한다.
# 셋 중 하나라도 틀리면 1로 끝난다. 가짜 결제사는 대조(verify.sh)가 끝날 때 내린다.
# 사용: after-measure.sh <회차 폴더> [--abort]. --abort는 확인 없이 가짜 결제사를 내리기만 한다.
set -uo pipefail
OUT=$1
FAKE_PG_DIR=$(cd "$(dirname "$0")" && pwd)

if [ "${2:-}" = "--abort" ]; then
  exec "$FAKE_PG_DIR/verify.sh" "$OUT" --abort
fi

failed=0

# 발송 배치·환불 대사가 결제사에 환불을 보내야 하므로 가짜 결제사를 띄워 둔 채 기다린다.
# 기다리지 않고 대조하면 대조가 취소 목록과 DB를 읽는 사이 발송 배치가 보낸 환불이 어긋난 것으로 보인다.
echo "## 환불 기다리기"
"$FAKE_PG_DIR/wait-refunds.sh" || failed=1

echo
echo "## 결제·환불 대조"
"$FAKE_PG_DIR/verify.sh" "$OUT" || failed=1

# 대조가 결제 정리를 기다리는 사이 결제 대사가 반려 환불을 새로 만들 수 있어 한 번 더 확인한다.
echo
echo "## 대조 뒤 환불 확인"
"$FAKE_PG_DIR/wait-refunds.sh" --limit-minutes 0 || failed=1

exit "$failed"
