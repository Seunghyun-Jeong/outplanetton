#!/bin/sh
# nginx 컨테이너가 시작할 때 이미지의 엔트리포인트 스크립트가 실행한다(docker-compose.yml, 실행 권한이 없으면 건너뛴다).
# nginx가 로그를 열기 전이라 파일만 옮기면 되고 reopen은 필요 없다. 옮긴 이름은 Filebeat의 *.log에 걸리지 않는다
set -eu
today=$(date +%Y%m%d)
for file in /var/log/nginx/access.log /var/log/nginx/error.log; do
  # 같은 날 다시 시작하면 먼저 옮긴 파일을 덮어쓰지 않는다
  if [ -s "$file" ] && [ ! -e "$file-$today" ]; then
    mv "$file" "$file-$today"
  fi
done
# 보관 14일(logging/elasticsearch/index-template.json과 같은 값). -mtime +13은 만 14일이 지난 파일이다
find /var/log/nginx -type f -name '*.log-*' -mtime +13 -delete
