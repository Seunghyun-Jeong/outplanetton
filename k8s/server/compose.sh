#!/usr/bin/env bash
# 서버의 compose 명령. 비밀값 파일 목록을 여기 한 곳에 둔다. 예: k8s/server/compose.sh --profile logs up -d
set -euo pipefail
cd "$(dirname "$0")/../.."
exec docker compose \
  --env-file k8s/server/secrets.env --env-file k8s/server/dm-secrets.env --env-file k8s/server/compose.env \
  --env-file k8s/server/backup.env \
  -f docker-compose.yml -f docker-compose.server.yml "$@"
