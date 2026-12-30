#!/usr/bin/env bash
# 알림(notification-events.DLT), 회원(member-events.DLT), 차단 이벤트(block-events.DLT)의 DLT 보기와 다시 보내기.
# docker compose의 kafka 컨테이너 안 Kafka 도구를 쓴다. 토픽을 적지 않으면 notification-events다.
#
#   scripts/notification-dlt.sh show [토픽]     DLT를 처음부터 읽어 파티션, 키, 헤더(예외 메시지 포함), 값을 출력한다
#   scripts/notification-dlt.sh replay [토픽]   DLT의 메시지를 키를 유지한 채 원래 토픽으로 다시 보낸다
#
# replay는 컨슈머 그룹 notification-dlt-replay로 DLT를 읽으므로 지난번에 보낸 메시지는 다시 보내지 않는다.
# 실패 원인(DB 장애, 버그)을 고친 뒤에 실행한다. 원인이 그대로면 다시 실패해서 DLT에 또 쌓인다.
#
# 다시 보내도 안전한 이유:
#  - 메시지가 이미 반영됐어도 소비자가 eventId로 걸러 내므로 알림이 두 번 생기지 않는다(processed_notification_event).
#  - DLT에서 늦게 돌아온 좋아요나 팔로우가 이미 반영된 취소를 뒤집지 못한다. 키별 마지막 반영 시각보다 오래된 이벤트는 버린다
#    (notification_latest_action).
#  두 기록은 DLT 보관 기간(14일) 동안 남아 있다. 그보다 오래된 DLT 메시지는 어차피 브로커가 지운다.
#  - 회원 이벤트는 DM 회원 사본보다 버전이 큰 것만 반영하고 탈퇴한 사본은 바꾸지 않는다.
#  - 차단 이벤트도 DM 차단 사본보다 버전이 큰 것만 반영한다. 차단 때의 알림 삭제는 이벤트보다 먼저 생긴 알림만 지운다.
#
# 읽을 수 없는 JSON처럼 다시 넣어도 반영되지 않는 메시지는 걸러 내지 않는다. 다시 넣으면 소비자가 바로 DLT로 돌려보낸다.
# 그런 메시지는 다시 넣을 대상이 아니라 코드를 고칠 대상이다. 그래서 replay는 시작할 때 DLT에 남아 있던 개수(N)만큼만 읽어
# 넣고 끝낸다. 끝없이 읽으면 돌아온 메시지를 다시 읽어 넣는 일이 끝나지 않는다.
#
# JSON 값에는 탭과 줄바꿈이 없어서(Jackson이 한 줄로 쓴다) 콘솔 도구의 "키<탭>값" 한 줄 형식으로 주고받을 수 있다.
set -euo pipefail

cd "$(dirname "$0")/.."

BOOTSTRAP="localhost:9092"
TOPIC="${2:-notification-events}"
case "$TOPIC" in
  notification-events|member-events|block-events) ;;
  *) echo "토픽은 notification-events, member-events, block-events 중 하나: $TOPIC" >&2; exit 1 ;;
esac
DLT="$TOPIC.DLT"
REPLAY_GROUP="notification-dlt-replay"
BIN="/opt/kafka/bin"
# 더 올 메시지가 없다고 보고 끝내기까지 기다리는 시간(밀리초)
IDLE_MS=5000

case "${1:-}" in
  show)
    # 마지막에 나오는 TimeoutException은 더 읽을 메시지가 없어 끝났다는 뜻이다
    docker compose exec -T kafka "$BIN/kafka-console-consumer.sh" \
      --bootstrap-server "$BOOTSTRAP" --topic "$DLT" --from-beginning --timeout-ms "$IDLE_MS" \
      --property print.partition=true --property print.key=true --property print.headers=true
    ;;
  replay)
    # 아직 안 보낸 개수: 파티션마다 (끝 오프셋 - 시작점)의 합. 시작점은 replay 그룹이 커밋한 오프셋이고, 없으면 처음 오프셋이다.
    # 컨테이너 안에서 돌릴 스크립트는 stdin으로 넘기고 값은 인자로 준다(따옴표 중첩을 피하려고)
    PENDING=$(docker compose exec -T kafka sh -s "$BIN" "$BOOTSTRAP" "$DLT" "$REPLAY_GROUP" <<'COUNT'
bin=$1; bootstrap=$2; topic=$3; group=$4
{
  "$bin/kafka-get-offsets.sh" --bootstrap-server "$bootstrap" --topic "$topic" --time -2 | sed 's/^/B:/'
  "$bin/kafka-consumer-groups.sh" --bootstrap-server "$bootstrap" --describe --group "$group" 2>/dev/null \
    | awk -v t="$topic" '$2 == t && $4 ~ /^[0-9]+$/ { print "C:" $2 ":" $3 ":" $4 }'
  "$bin/kafka-get-offsets.sh" --bootstrap-server "$bootstrap" --topic "$topic" --time -1 | sed 's/^/E:/'
} | awk -F: '$1 == "B" { s[$3] = $4 + 0 }
             $1 == "C" && $4 + 0 > s[$3] { s[$3] = $4 + 0 }
             $1 == "E" { n += $4 - s[$3] }
             END { print n + 0 }'
COUNT
)
    if [ "$PENDING" -eq 0 ]; then
      echo "다시 넣을 메시지 없음"
      exit 0
    fi
    docker compose exec -T kafka sh -c "
      $BIN/kafka-console-consumer.sh --bootstrap-server $BOOTSTRAP --topic $DLT \\
        --group $REPLAY_GROUP --from-beginning --max-messages $PENDING --timeout-ms $IDLE_MS --property print.key=true \\
      | $BIN/kafka-console-producer.sh --bootstrap-server $BOOTSTRAP --topic $TOPIC \\
        --property parse.key=true"
    echo "$PENDING 건을 $TOPIC 으로 다시 넣었다"
    ;;
  *)
    echo "사용법: $0 show|replay [notification-events|member-events|block-events]" >&2
    exit 1
    ;;
esac
