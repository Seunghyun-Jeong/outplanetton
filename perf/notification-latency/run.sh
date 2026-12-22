#!/usr/bin/env bash
# 알림 지연 측정 1회. 사용: ./run.sh <main|multi|819736f> <회차> [smoke]
#   main: 지금 코드, 서버 한 대. multi: 지금 코드, 서버 두 대(받는 사람은 A에 접속하고 좋아요는 B로 보내
#         모든 푸시가 서버를 건너간다). 819736f: 옛 코드, 서버 한 대
#   smoke: 평소 30초 + 몰림 10초로 줄여 파일이 다 나오는지만 본다
# 환경 변수 RESULTS_DIR로 결과를 둘 폴더를 바꿀 수 있다(스모크 결과를 저장소 밖에 두려고).
#
# 하는 일: 1) MySQL, Prometheus(, Kafka) 준비 2) sns_perf DB를 비우고 앱 기동 3) 시드 4) k6
#         5) 알림이 다 만들어질 때까지 대기 6) 결과 저장 7) 앱 종료
# multi는 같은 sns_perf DB, Kafka, Redis를 두 앱이 나눠 쓴다. 앱 A가 스키마를 만든 뒤에 B를 띄운다(ddl update가 동시에 돌지 않게).
# 앱은 819736f이면 git archive로 풀어 계측 패치를 적용해 쓰고, main이면 작업 폴더 그대로 쓴다.
set -euo pipefail

VERSION=${1:?판(main 또는 819736f)을 넘겨 주세요}
ROUND=${2:?회차 번호를 넘겨 주세요}
PROFILE=${3:-full}

HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
WORK=$HERE/.work
RESULTS=${RESULTS_DIR:-$HERE/results}/$VERSION-$ROUND
OLD_COMMIT=819736f

APP_PORT=8091
MANAGEMENT_PORT=8093   # prometheus.yml의 타깃과 같은 값
# 앱 B(multi). 8095~8098은 시연 앱이 쓰고 있어 피한다. 관리 포트는 prometheus.yml의 타깃과 같은 값
APP_B_PORT=8101
MANAGEMENT_B_PORT=8103
PROM_PORT=9099
MYSQL_PORT=3307

case "$PROFILE" in
  full)  BASE_SECONDS=300; SPIKE_START=150; SPIKE_SECONDS=30; WARMUP_SECONDS=30 ;;
  smoke) BASE_SECONDS=30;  SPIKE_START=15;  SPIKE_SECONDS=10;  WARMUP_SECONDS=5 ;;
  *) echo "profile은 full 또는 smoke여야 합니다: $PROFILE" >&2; exit 1 ;;
esac
BASE_RPS=30
SPIKE_RPS=300
LIKE_START_SECONDS=15   # load.js의 LIKE_START_SECONDS와 같은 값

SERVERS=1
case "$VERSION" in
  main|"$OLD_COMMIT") ;;
  multi) SERVERS=2 ;;
  *) echo "판은 main, multi, $OLD_COMMIT 중 하나여야 합니다: $VERSION" >&2; exit 1 ;;
esac
[ -e "$RESULTS" ] && { echo "이미 있습니다: $RESULTS" >&2; exit 1; }
PORTS="$APP_PORT $MANAGEMENT_PORT"
[ "$SERVERS" -eq 2 ] && PORTS="$PORTS $APP_B_PORT $MANAGEMENT_B_PORT"
for port in $PORTS; do
  if lsof -iTCP:"$port" -sTCP:LISTEN -nP >/dev/null 2>&1; then
    echo "포트 $port 를 이미 쓰고 있습니다" >&2; exit 1
  fi
done

perf_compose() { docker compose -p sns-perf -f "$HERE/compose.yml" "$@"; }
mysql_perf() { perf_compose exec -T -e MYSQL_PWD=perf mysql mysql -uroot sns_perf "$@"; }

APP_PIDS=()
cleanup() {
  for pid in ${APP_PIDS[@]+"${APP_PIDS[@]}"}; do
    if kill -0 "$pid" 2>/dev/null; then
      kill "$pid" 2>/dev/null || true
      wait "$pid" 2>/dev/null || true
    fi
  done
}
trap cleanup EXIT

mkdir -p "$RESULTS" "$WORK/cwd"

echo "[1/7] MySQL, Prometheus 준비"
perf_compose up -d --wait
if [ "$VERSION" != "$OLD_COMMIT" ]; then
  # 이전 회차의 메시지와 오프셋이 남지 않도록 Kafka를 매번 새로 띄운다. 같은 compose의 Redis도 같이 다시 뜬다(푸시 채널을 비우려는 것)
  docker compose -f "$ROOT/docker-compose.yml" down >/dev/null 2>&1 || true
  docker compose -f "$ROOT/docker-compose.yml" up -d >/dev/null
  docker wait "$(docker compose -f "$ROOT/docker-compose.yml" ps -aq kafka-init)" >/dev/null
fi

echo "[2/7] 코드 준비와 빌드 ($VERSION)"
if [ "$VERSION" != "$OLD_COMMIT" ]; then
  APP_DIR=$ROOT
  LIBS=$ROOT/sns-app/build/libs
  COMMIT=$(git -C "$ROOT" rev-parse --short HEAD)$(git -C "$ROOT" diff --quiet HEAD -- sns-app settings.gradle || echo "+uncommitted")
else
  APP_DIR=$WORK/old-$OLD_COMMIT
  LIBS=$APP_DIR/build/libs
  if [ ! -d "$APP_DIR" ]; then
    mkdir -p "$APP_DIR"
    git -C "$ROOT" archive "$OLD_COMMIT" | tar -x -C "$APP_DIR"
    (cd "$APP_DIR" && patch -p1 < "$HERE/instrument-819736f.patch" >/dev/null)
  fi
  COMMIT=$OLD_COMMIT
fi
(cd "$APP_DIR" && ./gradlew bootJar -x test --console=plain -q)
JAR=$(ls "$LIBS"/*.jar | grep -v -- '-plain.jar' | head -1)

echo "[3/7] sns_perf DB를 비우고 앱 기동"
mysql_perf -e "DROP DATABASE IF EXISTS sns_perf; CREATE DATABASE sns_perf" >/dev/null 2>&1
# 앱을 빈 폴더에서 띄운다. 저장소 루트의 secrets.properties(로컬 DB 계정)를 읽지 않고 환경 변수만 쓰게 하려는 것이다.
# bootRun 대신 bootJar를 쓴다. bootRun은 devtools가 붙고 gradle이 부모 프로세스로 남아 측정에 끼어든다
# 인자: 로그 파일 이름, 서비스 포트, 관리 포트. health가 UP이 될 때까지 기다린다
start_app() {
  local log=$1 port=$2 mgmt=$3
  (
    cd "$WORK/cwd"
    SERVER_PORT=$port \
    MANAGEMENT_PORT=$mgmt \
    SPRING_DATASOURCE_URL="jdbc:mysql://localhost:$MYSQL_PORT/sns_perf?serverTimezone=UTC&characterEncoding=UTF-8" \
    DB_USERNAME=root DB_PASSWORD=perf \
    JWT_SECRET=perf-measure-secret-perf-measure-secret-0123456789 \
    SPRING_JPA_SHOW_SQL=false \
    exec java -jar "$JAR"
  ) > "$RESULTS/$log" 2>&1 &
  local pid=$!
  APP_PIDS+=("$pid")
  for _ in $(seq 1 120); do
    if curl -sf "http://localhost:$mgmt/actuator/health" >/dev/null 2>&1; then return 0; fi
    kill -0 "$pid" 2>/dev/null || { echo "앱이 죽었습니다. $RESULTS/$log 확인" >&2; exit 1; }
    sleep 1
  done
  echo "health가 UP이 되지 않았습니다: $mgmt" >&2; exit 1
}

start_app app.log "$APP_PORT" "$MANAGEMENT_PORT"
LIKE_URL="http://localhost:$APP_PORT"
if [ "$SERVERS" -eq 2 ]; then
  start_app app-b.log "$APP_B_PORT" "$MANAGEMENT_B_PORT"
  LIKE_URL="http://localhost:$APP_B_PORT"   # 받는 사람은 A에 접속하고 좋아요는 B로 보낸다
fi

echo "[4/7] 시드"
mysql_perf < "$HERE/seed.sql" >/dev/null 2>&1
mysql_perf -e "SHOW CREATE TABLE notification\G SHOW CREATE TABLE notification_outbox\G" > "$RESULTS/schema.txt" 2>/dev/null

echo "[5/7] k6 ($PROFILE: 평소 ${BASE_RPS}/s ${BASE_SECONDS}초, ${SPIKE_START}초 지점에서 +${SPIKE_RPS}/s ${SPIKE_SECONDS}초)"
set +e
k6 run \
  -e BASE_URL="http://localhost:$APP_PORT" -e LIKE_URL="$LIKE_URL" \
  -e BASE_RPS=$BASE_RPS -e BASE_SECONDS=$BASE_SECONDS \
  -e SPIKE_RPS=$SPIKE_RPS -e SPIKE_START=$SPIKE_START -e SPIKE_SECONDS=$SPIKE_SECONDS \
  -e SUMMARY_PATH="$RESULTS/k6-summary.json" \
  "$HERE/load.js" 2>&1 | tee "$RESULTS/k6.log" | grep -E "likes_|pushes_|http_req_failed|iterations|dropped|running|ERRO" | tail -20
K6_STATUS=${PIPESTATUS[0]}
set -e
[ "$K6_STATUS" -eq 0 ] || { echo "k6가 실패했습니다($K6_STATUS). $RESULTS/k6.log 확인" >&2; exit 1; }
T0_MS=$(grep -o 'LOAD_T0_EPOCH_MS=[0-9]*' "$RESULTS/k6.log" | head -1 | cut -d= -f2)
[ -n "$T0_MS" ] || { echo "k6 로그에서 T0를 찾지 못했습니다" >&2; exit 1; }
k6_counter() {
  python3 - "$RESULTS/k6-summary.json" "$1" <<'PY'
import json, sys
m = json.load(open(sys.argv[1]))["metrics"].get(sys.argv[2], {})
print(int(m.get("values", m).get("count", 0)))
PY
}
LIKES_OK=$(k6_counter likes_ok)
PUSHES_RECEIVED=$(k6_counter pushes_received)

echo "[6/7] 알림이 다 만들어질 때까지 대기 (기대 $LIKES_OK 건)"
DRAINED=false
DRAIN_START=$(date +%s)
for _ in $(seq 1 180); do
  DONE=$(mysql_perf -N -e "SELECT COUNT(*) FROM notification" 2>/dev/null | tr -d '[:space:]')
  PENDING=$(mysql_perf -N -e "SELECT COUNT(*) FROM notification_outbox WHERE processed_at IS NULL AND failed_at IS NULL" 2>/dev/null | tr -d '[:space:]')
  if [ "$DONE" -ge "$LIKES_OK" ] && [ "$PENDING" -eq 0 ]; then DRAINED=true; break; fi
  sleep 1
done
DRAIN_SECONDS=$(( $(date +%s) - DRAIN_START ))
echo "  알림 ${DONE}건, 미처리 Outbox ${PENDING}건, 대기 ${DRAIN_SECONDS}초, 완료=$DRAINED"
# 마지막 알림 뒤 Prometheus가 두 번 이상 긁어 가도록 기다린다
sleep 12
END_S=$(date +%s)

echo "[7/7] 결과 저장 -> $RESULTS"
START_S=$(( T0_MS / 1000 - 10 ))
WINDOW=$(( END_S - START_S ))
prom() { curl -sfG "http://localhost:$PROM_PORT/api/v1/$1" "${@:2}"; }
# 서버가 둘이면 서버를 합산해 저장한다(분석 표는 서버 합산 기준). 서버별 값은 아래 prom-summary.json에 남는다
prom query_range --data-urlencode 'query=sum by (le, stage) (notification_delivery_latency_seconds_bucket)' \
  --data-urlencode "start=$START_S" --data-urlencode "end=$END_S" --data-urlencode step=5 > "$RESULTS/prom-buckets.json"
prom query_range --data-urlencode 'query={__name__=~"push_delivery_latency_seconds_(bucket|count|sum)|push_receive_total|push_publish_total|push_sessions|push_subscribed"}' \
  --data-urlencode "start=$START_S" --data-urlencode "end=$END_S" --data-urlencode step=5 > "$RESULTS/prom-push.json"
prom query_range --data-urlencode 'query={__name__=~"notification_delivery_latency_seconds_(count|sum|max)"}' \
  --data-urlencode "start=$START_S" --data-urlencode "end=$END_S" --data-urlencode step=5 > "$RESULTS/prom-summary.json"
prom query_range --data-urlencode 'query={__name__=~"kafka_consumer_fetch_manager_records_lag.*"}' \
  --data-urlencode "start=$START_S" --data-urlencode "end=$END_S" --data-urlencode step=5 > "$RESULTS/prom-kafka-lag.json"
prom query_range --data-urlencode 'query={__name__=~"process_cpu_usage|system_cpu_usage|jvm_memory_used_bytes|hikaricp_connections_active"}' \
  --data-urlencode "start=$START_S" --data-urlencode "end=$END_S" --data-urlencode step=5 > "$RESULTS/prom-resources.json"
{
  for q in 0.5 0.95 0.99; do
    prom query --data-urlencode "query=histogram_quantile($q, sum by (le, stage) (increase(notification_delivery_latency_seconds_bucket[${WINDOW}s])))" \
      --data-urlencode "time=$END_S"
    echo
  done
} > "$RESULTS/prom-quantiles.jsonl"

# 알림마다 "이벤트가 생긴 시각(Outbox)"과 "알림이 저장된 시각"의 차이. 두 컬럼 모두 datetime(6)이라 마이크로초까지 나온다
mysql_perf -B -e "
CREATE TEMPORARY TABLE ox AS
  SELECT id, recipient_id, created_at, processed_at,
         CAST(JSON_UNQUOTE(JSON_EXTRACT(payload, '\$.actorId')) AS UNSIGNED) AS actor_id,
         CAST(JSON_UNQUOTE(JSON_EXTRACT(payload, '\$.postId')) AS UNSIGNED) AS post_id
  FROM notification_outbox;
ALTER TABLE ox ADD INDEX (recipient_id, actor_id, post_id);
SELECT n.id AS notification_id, o.id AS outbox_id,
       DATE_FORMAT(o.created_at, '%Y-%m-%d %H:%i:%s.%f') AS outbox_created_at,
       DATE_FORMAT(o.processed_at, '%Y-%m-%d %H:%i:%s.%f') AS outbox_processed_at,
       DATE_FORMAT(n.created_at, '%Y-%m-%d %H:%i:%s.%f') AS notification_created_at,
       TIMESTAMPDIFF(MICROSECOND, o.created_at, n.created_at) / 1000 AS delay_ms
FROM ox o JOIN notification n
  ON n.recipient_id = o.recipient_id AND n.actor_id = o.actor_id AND n.post_id = o.post_id
ORDER BY o.id" 2>/dev/null | tr '\t' ',' > "$RESULTS/latency.csv"

python3 - "$RESULTS/meta.json" <<PY
import json, sys, platform, os
json.dump({
    "version": "$VERSION", "round": $ROUND, "servers": $SERVERS, "commit": "$COMMIT", "profile": "$PROFILE",
    "t0_epoch_ms": $T0_MS, "like_start_seconds": $LIKE_START_SECONDS,
    "base_rps": $BASE_RPS, "base_seconds": $BASE_SECONDS,
    "spike_rps": $SPIKE_RPS, "spike_start_seconds": $SPIKE_START, "spike_seconds": $SPIKE_SECONDS,
    "warmup_seconds": $WARMUP_SECONDS, "likes_ok": $LIKES_OK, "pushes_received_by_k6": $PUSHES_RECEIVED,
    "notifications": ${DONE:-0}, "pending_outbox": ${PENDING:-0},
    "drained": "$DRAINED" == "true", "drain_seconds": $DRAIN_SECONDS,
    "prometheus_end_epoch_s": $END_S, "cpus": os.cpu_count(), "machine": platform.platform(),
}, open(sys.argv[1], "w"), indent=2)
PY
gzip -f "$RESULTS"/app*.log
echo "완료: $RESULTS"
