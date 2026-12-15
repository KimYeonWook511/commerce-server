#!/usr/bin/env bash
# 운영 배포 버전을 판정한다. main PR의 배포 버전 검사와 CD의 태그 job이 같은 판정을 쓴다.
#
#   deploy-version.sh parse "<제목>"                 제목의 버전을 출력한다
#   deploy-version.sh above "<X.Y.Z>"                버전이 쓰인 버전 중 가장 큰 것보다 큰지 본다
#   deploy-version.sh check "<제목>" "<PR 브랜치>"   main PR의 제목·브랜치·버전을 본다
#
# above·check의 표준 입력은 쓰인 버전 목록이다. 한 줄에 태그 이름이나 머지 커밋 제목이 하나씩 온다.
# vX.Y.Z 태그와 parse가 받는 제목에서만 버전을 뽑고 그 밖의 줄은 무시한다.
set -euo pipefail

readonly TITLE_PATTERN='^Merge (release|hotfix)/([0-9]+\.[0-9]+\.[0-9]+) into main( \(#[0-9]+\))?$'
readonly TAG_PATTERN='^v([0-9]+\.[0-9]+\.[0-9]+)$'
readonly VERSION_PATTERN='^[0-9]+\.[0-9]+\.[0-9]+$'

usage() {
  cat >&2 <<'USAGE'
사용법:
  deploy-version.sh parse "<제목>"
  deploy-version.sh above "<X.Y.Z>"   < 쓰인 버전 목록
  deploy-version.sh check "<제목>" "<PR 브랜치>"   < 쓰인 버전 목록
USAGE
  exit 2
}

fail() {
  printf '%s\n' "$1" >&2
  exit 1
}

# 형식이 맞으면 "<release|hotfix> <X.Y.Z>"를 출력한다
title_parts() {
  [[ $1 =~ $TITLE_PATTERN ]] || return 1
  printf '%s %s\n' "${BASH_REMATCH[1]}" "${BASH_REMATCH[2]}"
}

parse_title_or_fail() {
  title_parts "$1" \
    || fail "제목이 'Merge release/X.Y.Z into main'이나 'Merge hotfix/X.Y.Z into main' 형식이 아니다: $1"
}

# 두 버전을 숫자로 비교해 -1·0·1을 출력한다
version_cmp() {
  local -a a b
  local i
  IFS=. read -r -a a <<<"$1"
  IFS=. read -r -a b <<<"$2"
  for i in 0 1 2; do
    if (( 10#${a[i]} > 10#${b[i]} )); then echo 1; return; fi
    if (( 10#${a[i]} < 10#${b[i]} )); then echo -1; return; fi
  done
  echo 0
}

used_versions=()

read_used_versions() {
  local line
  while IFS= read -r line || [[ -n $line ]]; do
    line=${line%$'\r'}
    if [[ $line =~ $TAG_PATTERN ]]; then
      used_versions+=("${BASH_REMATCH[1]}")
    elif [[ $line =~ $TITLE_PATTERN ]]; then
      used_versions+=("${BASH_REMATCH[2]}")
    fi
  done
}

require_above() {
  local version=$1 max="" v
  for v in ${used_versions[@]+"${used_versions[@]}"}; do
    if [[ -z $max || $(version_cmp "$v" "$max") == 1 ]]; then
      max=$v
    fi
  done
  if [[ -n $max && $(version_cmp "$version" "$max") != 1 ]]; then
    fail "버전 ${version}이 앞서 쓰인 가장 큰 버전 ${max}보다 크지 않다"
  fi
}

require_unused() {
  local version=$1 v
  for v in ${used_versions[@]+"${used_versions[@]}"}; do
    if [[ $(version_cmp "$version" "$v") == 0 ]]; then
      fail "버전 ${version}은 이미 쓰였다"
    fi
  done
}

cmd_parse() {
  local parts
  parts=$(parse_title_or_fail "$1")
  printf '%s\n' "${parts#* }"
}

cmd_above() {
  [[ $1 =~ $VERSION_PATTERN ]] || usage
  read_used_versions
  require_above "$1"
}

cmd_check() {
  local title=$1 branch=$2 parts kind version
  parts=$(parse_title_or_fail "$title")
  kind=${parts% *}
  version=${parts#* }
  if [[ $branch != "$kind/$version" ]]; then
    fail "PR 브랜치 '$branch'가 제목의 브랜치 '$kind/$version'와 다르다"
  fi
  read_used_versions
  require_unused "$version"
  require_above "$version"
}

case "${1:-}" in
  parse) (( $# == 2 )) || usage; cmd_parse "$2" ;;
  above) (( $# == 2 )) || usage; cmd_above "$2" ;;
  check) (( $# == 3 )) || usage; cmd_check "$2" "$3" ;;
  *) usage ;;
esac
