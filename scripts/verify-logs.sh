#!/usr/bin/env bash
# 띄워 둔 로그 수집 스택을 처음부터 끝까지 확인한다. 본 앱(8080)은 꺼 둔 채로 돌린다.
# 앱이 없으면 nginx가 502를 내고 error_log에 쿼리 문자열이 든 요청이 남아, 지워지는지까지 볼 수 있다.
# 실행: docker compose --profile logs up -d && scripts/verify-logs.sh
set -euo pipefail
cd "$(dirname "$0")/.."

run="$(date +%s)$RANDOM"
path="/verify-logs-$run"
secret="secret-$run"
app_log="logs/verify-logs-$run.json"
started=$(date -u -v-1M +%Y-%m-%dT%H:%M:%SZ 2>/dev/null || date -u -d '1 minute ago' +%Y-%m-%dT%H:%M:%SZ)
trap 'rm -f "$app_log"' EXIT

fail() { echo "실패: $*" >&2; exit 1; }
ok() { echo "통과: $*"; }

es() {
    local url=$1
    shift
    docker compose --profile logs exec -T elasticsearch sh -c \
        'curl -sS --fail-with-body -u "elastic:$ELASTIC_PASSWORD" -H "Content-Type: application/json" "$@"' \
        curl "http://localhost:9200$url" "$@"
}

search() {
    es "/logs-sns-default/_search?size=100" -d "{\"query\":$1}" | jq -c '.hits.hits[]._source'
}

# 조건에 맞는 문서가 도착할 때까지 기다렸다가 출력한다
wait_for() {
    local found
    for _ in $(seq 60); do
        found=$(search "$1")
        [ -n "$found" ] && { echo "$found"; return; }
        sleep 2
    done
    fail "120초 안에 도착하지 않았다: $1"
}

status=$(curl -s -o /dev/null -w '%{http_code}' "http://localhost:8000$path?q=$secret")
[ "$status" = 502 ] || fail "502가 아니라 $status. 본 앱(8080)을 끄고 실행한다"

line=""
for _ in $(seq 10); do
    line=$(grep -F "\"$path\"" logs/nginx/access.log || true)
    [ -n "$line" ] && break
    sleep 1
done
[ -n "$line" ] || fail "logs/nginx/access.log에 요청이 없다"
read -r _ request_id client_ip _ <<<"$line"

printf '{"@timestamp":"%s","log.level":"INFO","service.name":"verify-logs","message":"verify-logs %s","http.request.id":"%s"}\n' \
    "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$run" "$request_id" > "$app_log"

error=$(wait_for "{\"bool\":{\"filter\":[{\"term\":{\"url.path\":\"$path\"}},{\"term\":{\"event.dataset\":\"nginx.error\"}}]}}")
ok "nginx error_log 도착: $error"

wait_for "{\"bool\":{\"filter\":[{\"term\":{\"http.request.id\":\"$request_id\"}},{\"term\":{\"service.name\":\"verify-logs\"}}]}}" >/dev/null
by_id=$(wait_for "{\"term\":{\"http.request.id\":\"$request_id\"}}")
services=$(jq -r '.service.name' <<<"$by_id" | sort | paste -sd, -)
[ "$services" = "nginx,verify-logs" ] || fail "요청 ID $request_id 로 검색한 서비스: $services"
access=$(jq -c 'select(.service.name == "nginx")' <<<"$by_id")
ok "요청 ID 하나로 nginx와 앱 로그가 함께 검색됨: $access"

jq -e --arg path "$path" '.event.dataset == "nginx.access" and .url.path == $path
    and .http.request.method == "GET" and .http.response.status_code == 502
    and (.event.duration | type) == "number" and (.source.ip | endswith(".0") or endswith("::"))' \
    <<<"$access" >/dev/null || fail "접속 로그 필드가 기대와 다르다"
ok "접속 로그가 필드로 나뉘고 IP가 마스킹됨"

# 이번 실행 동안 저장된 문서 전부. 저장에 실패해 failure store로 간 문서도 같이 본다
stored=$(es "/logs-sns-default,logs-sns-default::failures/_search?size=10000&ignore_unavailable=true" \
    -d "{\"query\":{\"range\":{\"@timestamp\":{\"gte\":\"$started\"}}}}")
grep -qF "$path" <<<"$stored" || fail "검사할 문서를 읽지 못했다"
grep -qF "$secret" <<<"$stored" && fail "쿼리 문자열이 저장됐다"
grep -qwF "$client_ip" <<<"$stored" && fail "원래 IP가 저장됐다"
collector_logs=$(docker compose --profile logs logs --since "$started" filebeat logstash elasticsearch 2>&1)
grep -qF "$secret" <<<"$collector_logs" && fail "쿼리 문자열이 수집기 컨테이너 로그에 남았다"
ok "저장된 문서에 쿼리 문자열과 원래 IP가 없음"

stream=$(es /_data_stream/logs-sns-default)
jq -e '.data_streams[0] | .lifecycle.data_retention == "14d"
    and .next_generation_managed_by == "Data stream lifecycle"
    and .failure_store.lifecycle.data_retention == "14d"' <<<"$stream" >/dev/null || fail "보관 설정이 다르다: $stream"
explain=$(es /logs-sns-default/_lifecycle/explain)
jq -e '[.indices[].managed_by_lifecycle] | length > 0 and all' <<<"$explain" >/dev/null \
    || fail "lifecycle이 관리하지 않는 인덱스가 있다: $explain"
ok "보관 14일, data stream lifecycle이 관리함"
