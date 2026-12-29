# backup.sh와 restore.sh가 같이 쓰는 부분. 저장소 루트에서 source해서 쓰고, 끝날 때 "$work"를 지운다.
# 백업 버킷의 구조: dumps/<실행 시각>/sns.sql.gz, photos/(전체 사본), deleted-photos/<실행 시각>/(원본에서 지워진 사진)

# mysql-init.sh가 만드는 스키마와 같게 둔다
SCHEMAS=(sns_db sns_notification sns_dm)
# 실행 시각(UTC). 문자열 비교가 곧 시간 비교다
STAMP_PATTERN='^[0-9]{8}T[0-9]{6}Z$'
# mktemp -d는 소유자만 읽을 수 있다. 덤프를 잠시 둔다
work=$(mktemp -d)

compose() { bash k8s/server/compose.sh "$@"; }
# docker-compose.server.yml의 rclone. 컨테이너에서 "$work"는 /work다
run_rclone() { compose run --rm -T -v "$work:/work" rclone "$@" </dev/null; }
# MySQL 컨테이너 안에서 root로 실행한다. 비밀번호가 명령줄 인자에 남지 않게 컨테이너의 환경 변수를 쓴다
in_mysql() { compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec "$@"' sh "$@"; }
# 덤프가 중간에 끊기지 않았는지. mysqldump는 끝까지 쓰면 마지막 줄을 남긴다
dump_completed() { tail -n 1 "$1" | grep -q '^-- Dump completed'; }
