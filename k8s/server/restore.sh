#!/usr/bin/env bash
# backup.sh가 올린 백업으로 DB와 사진을 되돌린다. 서버에서 root로 실행한다:
#   k8s/server/restore.sh <실행 시각>    (실행 시각은 백업 버킷 dumps/의 폴더 이름)
# 앱을 내린 상태에서 실행한다. 앱이 뜨면 ddl-auto=update가 테이블을 만들고, 복원 중의 쓰기가 백업과 섞인다.
# 새 서버라면 compose.sh up -d로 compose만 띄우고 복원한 뒤 배포한다.
# 세 스키마에 테이블이 있거나 원본 사진 버킷이 비어 있지 않으면 아무것도 바꾸지 않는다.
# 그래서 DB를 넣은 뒤에 실패하면, mysql-data 볼륨(지우고 compose.sh up -d)과 원본 사진 버킷을 비우고 다시 실행한다.
# 스키마의 계정은 MySQL의 첫 시작에 mysql-init.sh가 만든 것을 쓴다
set -euo pipefail
cd "$(dirname "$0")/../.."
source k8s/server/backup-common.sh
trap 'rm -rf "$work"' EXIT

fail() { echo "$*" >&2; exit 1; }

stamp=${1:-}
[[ $stamp =~ $STAMP_PATTERN ]] || fail '사용법: restore.sh <실행 시각> (예: 20261229T190000Z)'

schema_list=$(printf "'%s'," "${SCHEMAS[@]}")
tables=$(in_mysql mysql -uroot -N -e \
  "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema IN (${schema_list%,})" </dev/null)
[[ $tables == 0 ]] || fail "DB에 테이블이 ${tables}개 있어 복원하지 않는다"
photos=$(run_rclone lsf -R --files-only photos:)
[[ -z $photos ]] || fail '원본 사진 버킷이 비어 있지 않아 복원하지 않는다'

# DB를 바꾸기 전에 덤프를 끝까지 받아 확인한다
run_rclone copyto "backup:dumps/$stamp/sns.sql.gz" /work/sns.sql.gz
gunzip "$work/sns.sql.gz"
dump_completed "$work/sns.sql" || fail '덤프가 중간에 끊겨 있다'
deleted=$(run_rclone lsf --dirs-only backup:deleted-photos)

in_mysql mysql -uroot < "$work/sns.sql"

run_rclone copy --checksum backup:photos photos:
# 덤프보다 나중에(같은 실행 포함) 지워진 사진은 덤프의 글이 아직 가리킨다
for name in $deleted; do
  name=${name%/}
  if [[ $name =~ $STAMP_PATTERN && ! $name < $stamp ]]; then
    run_rclone copy --checksum "backup:deleted-photos/$name" photos:
  fi
done

echo "복원 완료 ($stamp)"
