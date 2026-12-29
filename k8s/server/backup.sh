#!/usr/bin/env bash
# DB 덤프와 사진을 백업 저장소(backup.env)에 올리고 14일 지난 것을 지운다. 서버에서 root로 실행하고,
# 매일 systemd/sns-backup.timer가 돌린다. 결과는 logs/backup.json에 남아 Filebeat가 읽는다. 복원은 restore.sh
set -euo pipefail
cd "$(dirname "$0")/../.."
source k8s/server/backup-common.sh

# 보관 14일(logging/elasticsearch/index-template.json의 로그 보관과 같은 값이지만 따로 바꿀 수 있다)
RETENTION_DAYS=14
stamp=$(date -u +%Y%m%dT%H%M%SZ)
step='DB 덤프'

# 앱 로그와 같은 ECS JSON. 값이 섞일 수 있는 명령 출력은 넣지 않는다(journal에는 남는다)
log() {
  mkdir -p logs
  printf '{"@timestamp":"%s","log.level":"%s","service.name":"backup","message":"%s"}\n' \
    "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$1" "$2" >> logs/backup.json
}
finish() {
  local status=$?
  rm -rf "$work"
  if ((status)); then
    log ERROR "백업 실패: $step ($stamp)"
  fi
  exit "$status"
}
trap finish EXIT

# 세 스키마의 시점이 맞게 한 트랜잭션으로 뜬다
in_mysql mysqldump -uroot --single-transaction --databases "${SCHEMAS[@]}" > "$work/sns.sql"
dump_completed "$work/sns.sql"
gzip "$work/sns.sql"
run_rclone copyto /work/sns.sql.gz "backup:dumps/$stamp/sns.sql.gz"

# 덤프 다음에 해야 덤프에 있는 글의 사진이 빠지지 않는다
step='사진 동기화'
run_rclone sync --checksum --backup-dir "backup:deleted-photos/$stamp" photos: backup:photos

# 여기까지 성공해야 지운다. photos/는 오래된 글의 사진이 있어 날짜로 지우지 않는다.
# 옮긴 사진의 수정 시각은 처음 올린 때라, 14일이 지났는지는 폴더 이름으로 판단한다
step='보관 기간이 지난 백업 삭제'
cutoff=$(date -u -v-"$RETENTION_DAYS"d +%Y%m%dT%H%M%SZ 2>/dev/null \
  || date -u -d "$RETENTION_DAYS days ago" +%Y%m%dT%H%M%SZ)
for folder in dumps deleted-photos; do
  names=$(run_rclone lsf --dirs-only "backup:$folder")
  for name in $names; do
    name=${name%/}
    if [[ $name =~ $STAMP_PATTERN && $name < $cutoff ]]; then
      run_rclone purge "backup:$folder/$name"
    fi
  done
done

log INFO "백업 완료 ($stamp)"
