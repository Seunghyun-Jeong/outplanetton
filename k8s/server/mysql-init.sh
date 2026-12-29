#!/usr/bin/env bash
# MySQL 컨테이너의 첫 시작에 스키마 3개와 스키마별 계정을 만든다. 계정은 자기 스키마에만 권한이 있다.
# 값에 따옴표와 역슬래시가 없다는 것은 check-env.sh가 확인한다.
# 여기서 실패해도 컨테이너는 다시 떠 healthy가 되고 초기화는 다시 돌지 않는다. 그때는 mysql-data 볼륨을 지운다
set -euo pipefail
create() {
  local schema=$1 user=$2 password=$3
  # GRANT의 스키마 이름에서 _는 아무 글자 하나를 뜻해 이스케이프한다
  MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot <<SQL
CREATE DATABASE \`$schema\` CHARACTER SET utf8mb4;
CREATE USER '$user'@'%' IDENTIFIED BY '$password';
GRANT ALL PRIVILEGES ON \`${schema//_/\\_}\`.* TO '$user'@'%';
SQL
}

create sns_db "$DB_USERNAME" "$DB_PASSWORD"
create sns_notification "$NOTIFICATION_DB_USERNAME" "$NOTIFICATION_DB_PASSWORD"
create sns_dm "$DM_DB_USERNAME" "$DM_DB_PASSWORD"
