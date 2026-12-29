#!/usr/bin/env bash
# k8s/server/의 backup.sh와 restore.sh를 그대로 실행해 백업, 보관 기간, 복원을 확인한다. 실행: scripts/verify-backup.sh
# 저장소의 파일을 임시 폴더에 복사해 돌리고, compose.sh만 별도 프로젝트(sns-backup-check)와 개발용 고정 값을 쓰는
# 것으로 바꾼다. 실제 env 파일은 읽지 않고, 끝나면 그 프로젝트의 컨테이너와 볼륨만 지운다.
# 두 번째 SeaweedFS(backupstore)가 Object Storage 역할을 한다
set -euo pipefail
repo=$(cd "$(dirname "$0")/.." && pwd)
tmp=$(mktemp -d)
project=sns-backup-check

fail() { echo "실패: $*" >&2; exit 1; }
ok() { echo "통과: $*"; }

mkdir -p "$tmp/k8s/server" "$tmp/files"
cp "$repo/docker-compose.yml" "$repo/docker-compose.server.yml" "$tmp/"
cp "$repo"/k8s/server/{backup.sh,backup-common.sh,restore.sh,mysql-init.sh} "$tmp/k8s/server/"
cd "$tmp"

# 출력과 로그에 남으면 안 되는 값에는 모두 secret을 넣었다
cat > check.env <<'ENV'
ELASTIC_PASSWORD=check-secret-elastic
KIBANA_PASSWORD=check-secret-kibana
LOGSTASH_PASSWORD=check-secret-logstash
MYSQL_ROOT_PASSWORD=check-secret-root
DB_USERNAME=check_app
DB_PASSWORD=check-secret-app
NOTIFICATION_DB_USERNAME=check_notification
NOTIFICATION_DB_PASSWORD=check-secret-notification
DM_DB_USERNAME=check_dm
DM_DB_PASSWORD=check-secret-dm
S3_ACCESS_KEY=check-source
S3_SECRET_KEY=check-secret-source
BACKUP_S3_ENDPOINT=http://backupstore:8333
BACKUP_S3_REGION=us-east-1
BACKUP_S3_BUCKET=sns-backup
BACKUP_S3_ACCESS_KEY=check-backup
BACKUP_S3_SECRET_KEY=check-secret-backup
ENV
# 서버용 compose의 172.17.0.1 포트는 맥에 없는 주소라 열지 않는다
cat > check.yml <<'YAML'
services:
  s3:
    ports: !reset []
  mysql:
    ports: !reset []
  backupstore:
    extends:
      file: docker-compose.yml
      service: s3
    ports: !reset []
    environment:
      AWS_ACCESS_KEY_ID: check-backup
      AWS_SECRET_ACCESS_KEY: check-secret-backup
      S3_BUCKET: sns-backup
    volumes:
      - backup-data:/data
volumes:
  backup-data:
YAML
cat > k8s/server/compose.sh <<SH
cd "$tmp"
exec docker compose -p $project --project-directory "$tmp" --env-file check.env \\
  -f docker-compose.yml -f docker-compose.server.yml -f check.yml "\$@"
SH

compose() { bash "$tmp/k8s/server/compose.sh" "$@"; }
cleanup() {
  compose down -v --remove-orphans >/dev/null 2>&1 || true
  rm -rf "$tmp"
}
trap cleanup EXIT

rc() { compose run --rm -T -v "$tmp/files:/files" rclone "$@" </dev/null 2>>"$tmp/rclone.err"; }
sql() { compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot -N --default-character-set=utf8mb4'; }
start() { compose up -d --wait mysql s3 backupstore >/dev/null 2>&1 || fail '컨테이너가 뜨지 않는다'; }

# 테이블별 건수와 CHECKSUM TABLE, 그리고 내용
db_snapshot() {
  local schema table
  for schema in sns_db sns_notification sns_dm; do
    for table in $(echo "SHOW TABLES FROM $schema" | sql); do
      echo "SELECT '$schema.$table', COUNT(*) FROM $schema.$table; CHECKSUM TABLE $schema.$table;
        SELECT * FROM $schema.$table ORDER BY 1;" | sql
    done
  done
}
table_count() {
  echo "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema IN ('sns_db', 'sns_notification', 'sns_dm')" | sql
}
# 원본 버킷의 사진별 해시
photo_snapshot() {
  rm -rf files/download && mkdir files/download
  rc copy photos: /files/download
  (cd files/download && find . -type f | sort | xargs shasum -a 256)
}
exists() { [ -n "$(rc lsf --files-only "$1")" ]; }
# 백업 저장소의 실행 시각 폴더 중 가장 최근 것
latest() { rc lsf --dirs-only backup:dumps | sort | tail -n 1 | tr -d /; }
days_ago() { date -u -v-"$1"d +%Y%m%dT%H%M%SZ 2>/dev/null || date -u -d "$1 days ago" +%Y%m%dT%H%M%SZ; }
backup() {
  # 실행 시각이 폴더 이름이라 같은 초에 두 번 돌면 섞인다
  sleep 1
  bash k8s/server/backup.sh >>"$tmp/output" 2>&1
}
restore() { bash k8s/server/restore.sh "$1" >>"$tmp/output" 2>&1; }

compose down -v --remove-orphans >/dev/null 2>&1 || true
start
for _ in $(seq 30); do
  rc lsf backup: >/dev/null && rc lsf photos: >/dev/null && break
  sleep 2
done

for schema in sns_db sns_notification sns_dm; do
  sql <<SQL
CREATE TABLE $schema.sample (id BIGINT AUTO_INCREMENT PRIMARY KEY, body VARCHAR(100), note VARCHAR(100), at DATETIME(6));
INSERT INTO $schema.sample (body, note, at) VALUES
  ('한글 $schema', NULL, '2026-12-28 01:02:03.123456'), ('이모지 🌟🚀', '', NULL), (NULL, '따옴표 '' \\\\ ;', NOW(6));
CREATE TABLE $schema.child (id BIGINT PRIMARY KEY, sample_id BIGINT, FOREIGN KEY (sample_id) REFERENCES $schema.sample (id));
INSERT INTO $schema.child VALUES (1, 1), (2, 3);
SQL
done
mkdir files/upload
for name in a.jpg b.png c_gif.gif old.jpg; do
  head -c 70000 /dev/urandom > "files/upload/$name"
done
# 오래전에 올린 사진
touch -t 202001010000 files/upload/old.jpg
rc copy /files/upload photos:

db_before=$(db_snapshot)
photos_before=$(photo_snapshot)
[ "$(wc -l <<<"$photos_before" | tr -d ' ')" = 4 ] || fail "원본 사진 준비: $photos_before"

backup || fail "첫 백업: $(cat output)"
first=$(latest)
exists "backup:dumps/$first/sns.sql.gz" || fail '덤프가 없다'
ok "첫 백업 $first"

rc deletefile photos:a.jpg
backup || fail "두 번째 백업: $(cat output)"
second=$(latest)
exists "backup:deleted-photos/$second/a.jpg" || fail '지운 사진이 deleted-photos/에 없다'
! exists backup:photos/a.jpg || fail '지운 사진이 photos/에 남았다'
ok '원본에서 지운 사진은 deleted-photos/로 감'

expired=$(days_ago 15)
kept=$(days_ago 13)
echo placeholder > files/marker
for folder in dumps deleted-photos; do
  rc copyto /files/marker "backup:$folder/$expired/marker"
  rc copyto /files/marker "backup:$folder/$kept/marker"
done

# 실패한 백업은 오래된 것을 지우지 않는다. 원본 저장소, 백업 저장소, MySQL을 하나씩 끈다
for service in s3 backupstore mysql; do
  compose stop "$service" >/dev/null 2>&1
  errors=$(grep -c '"log.level":"ERROR"' logs/backup.json || true)
  ! backup || fail "$service 를 껐는데 백업이 성공했다"
  [ "$(grep -c '"log.level":"ERROR"' logs/backup.json)" = $((errors + 1)) ] || fail "$service: ERROR 로그가 없다"
  start
  for folder in dumps deleted-photos; do
    exists "backup:$folder/$expired/marker" || fail "$service: 실패한 백업이 $folder 의 오래된 것을 지웠다"
  done
done
ok '실패하면 0이 아닌 코드와 ERROR 로그를 남기고 오래된 것을 지우지 않음'

backup || fail "세 번째 백업: $(cat output)"
for folder in dumps deleted-photos; do
  ! exists "backup:$folder/$expired/marker" || fail "$folder 의 15일 전 것이 남았다"
  exists "backup:$folder/$kept/marker" || fail "$folder 의 13일 전 것이 지워졌다"
done
exists backup:photos/old.jpg || fail 'photos/의 오래된 사진이 지워졌다'
exists "backup:dumps/$first/sns.sql.gz" || fail '최근 덤프가 지워졌다'
ok '14일 지난 덤프와 지워진 사진만 지움'

! restore "$first" || fail '테이블이 있는 DB에 복원했다'
[ "$(db_snapshot)" = "$db_before" ] || fail '거부한 복원이 DB를 바꿨다'
! exists photos:a.jpg || fail '거부한 복원이 원본 버킷을 바꿨다'
ok '비어 있지 않은 DB에는 복원하지 않음'

compose rm -sf mysql >/dev/null 2>&1
docker volume rm "${project}_mysql-data" >/dev/null
start
! restore "$first" || fail '원본 버킷에 사진이 있는데 복원했다'
[ "$(table_count)" = 0 ] || fail '거부한 복원이 DB를 바꿨다'
ok '비어 있지 않은 원본 버킷에는 복원하지 않음'

rc delete photos:
[ -z "$(rc lsf -R photos:)" ] || fail '원본 버킷이 비지 않았다'
! restore 20200101T000000Z || fail '없는 덤프를 복원했다'
[ "$(table_count)" = 0 ] || fail '없는 덤프 복원이 DB를 바꿨다'
restore "$first" || fail "복원: $(cat output)"
[ "$(db_snapshot)" = "$db_before" ] || fail "복원한 DB가 다르다: $(diff <(echo "$db_before") <(db_snapshot))"
photos_after=$(photo_snapshot)
[ "$photos_after" = "$photos_before" ] || fail "복원한 사진이 다르다: $photos_after"
ok '빈 DB와 버킷에 복원하면 건수, 내용, 사진 해시가 같고 백업 뒤에 지운 사진도 돌아옴'

[ -s logs/backup.json ] || fail 'logs/backup.json이 없다'
jq -se 'all(.["service.name"] == "backup" and has("@timestamp") and has("log.level") and has("message"))' \
  logs/backup.json >/dev/null || fail 'backup.json의 형식이 다르다'
! grep -q 'secret' logs/backup.json output || fail '비밀값이 로그나 출력에 남았다'
ok '로그와 화면 출력에 비밀값이 없음'
