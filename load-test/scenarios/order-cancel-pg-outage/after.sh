#!/usr/bin/env bash
# 측정 뒤 환불을 기다리고 가짜 결제사 기록과 DB를 대조한 뒤 가짜 결제사를 내린다. 내용은 load-test/fake-pg/after-measure.sh에 있다.
exec "$(dirname "$0")/../../fake-pg/after-measure.sh" "$@"
