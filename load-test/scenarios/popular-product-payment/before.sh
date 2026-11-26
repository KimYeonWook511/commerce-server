#!/usr/bin/env bash
# 가짜 결제사를 띄운다. 내용은 load-test/fake-pg/start.sh에 있다.
exec "$(dirname "$0")/../../fake-pg/start.sh" "$@"
