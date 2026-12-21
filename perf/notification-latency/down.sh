#!/usr/bin/env bash
# 측정용 컨테이너(MySQL, Prometheus, 시연용 nginx)와 루트 compose의 Kafka를 내린다. 측정 데이터는 results/에 따로 남아 있다.
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
docker compose -p sns-perf -f "$HERE/compose.yml" --profile demo down -v
docker compose -f "$HERE/../../docker-compose.yml" down
