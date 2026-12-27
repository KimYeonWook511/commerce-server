#!/usr/bin/env bash
# 배포처럼 컨테이너를 지우고 새로 만들어도 파일 로그가 남는지, 콘솔 로그에 크기 제한이 걸리는지 확인한다.
# 저장소의 docker-compose.prod.yml과 Dockerfile의 작업 폴더를 그대로 쓰고, 서버 대신 한 줄을 쓰는 이미지를 띄운다.
set -euo pipefail

root=$(git rev-parse --show-toplevel)
container=commerce-backend
network=commerce-network
export IMAGE_NAME=log-volume-check
export COMPOSE_PROJECT_NAME=log-volume-check

if docker ps -a --format '{{.Names}}' | grep -qx "$container"; then
  echo "이미 ${container} 컨테이너가 있어 확인하지 않는다" >&2
  exit 1
fi

# macOS의 임시 폴더는 링크라, 실제 경로로 바꾸지 않으면 Docker가 이 컴퓨터의 폴더에 연결하지 않는다
work=$(cd "$(mktemp -d)" && pwd -P)
created_network=false
compose() { docker compose -f "$work/docker-compose.prod.yml" "$@"; }

cleanup() {
  compose down >/dev/null 2>&1 || true
  docker image rm "$IMAGE_NAME:latest" >/dev/null 2>&1 || true
  if [ "$created_network" = true ]; then docker network rm "$network" >/dev/null 2>&1 || true; fi
  rm -f "$work/docker-compose.prod.yml" "$work/.env.prod" "$work/Dockerfile" "$work/logs/app.log"
  rmdir "$work/logs" "$work" 2>/dev/null || true
}
trap cleanup EXIT

cp "$root/docker-compose.prod.yml" "$work/"
: > "$work/.env.prod"
{
  grep -E '^(FROM|WORKDIR) ' "$root/Dockerfile"
  echo "CMD [\"sh\", \"-c\", \"trap 'exit 0' TERM; mkdir -p logs; echo \$(hostname) >> logs/app.log; sleep 600 & wait\"]"
} > "$work/Dockerfile"
docker build -q -t "$IMAGE_NAME:latest" -f "$work/Dockerfile" "$work" >/dev/null

if ! docker network inspect "$network" >/dev/null 2>&1; then
  docker network create "$network" >/dev/null
  created_network=true
fi

lines() { if [ -f "$work/logs/app.log" ]; then wc -l < "$work/logs/app.log" | tr -d ' '; else echo 0; fi; }
wait_lines() {
  for _ in $(seq 1 10); do [ "$(lines)" = "$1" ] && return 0; sleep 0.5; done
  echo "로그 파일의 줄 수가 $1이어야 하는데 $(lines)이다" >&2
  return 1
}

[ ! -e "$work/logs" ]
compose up -d >/dev/null 2>&1
wait_lines 1
first=$(head -n 1 "$work/logs/app.log")

log_config=$(docker inspect -f '{{.HostConfig.LogConfig.Type}} {{index .HostConfig.LogConfig.Config "max-size"}} {{index .HostConfig.LogConfig.Config "max-file"}}' "$container")
if [ "$log_config" != "json-file 10m 3" ]; then
  echo "콘솔 로그 설정이 다르다: $log_config" >&2
  exit 1
fi

compose down >/dev/null 2>&1
compose up -d >/dev/null 2>&1
wait_lines 2
if [ "$(head -n 1 "$work/logs/app.log")" != "$first" ]; then
  echo "앞선 로그 줄이 바뀌었다" >&2
  exit 1
fi

echo "컨테이너를 다시 만들어도 로그가 남고, 콘솔 로그 제한이 걸린다"
