#!/usr/bin/env bash
# 가짜 결제사 기록과 DB를 대조하고 가짜 결제사를 내린다. 내용은 load-test/fake-pg/verify.sh에 있다.
exec "$(dirname "$0")/../../fake-pg/verify.sh" "$@"
