#!/usr/bin/env bash
# 서버의 env 파일 확인. root만 읽을 수 있고, .example의 키가 모두 채워져 있어야 한다
set -euo pipefail
cd "$(dirname "$0")/../.."

failed=0
for pair in secrets.env:k8s/secrets.env.example dm-secrets.env:k8s/dm-secrets.env.example \
    compose.env:k8s/server/compose.env.example backup.env:k8s/server/backup.env.example \
    site.env:k8s/server/site.env.example; do
  file=k8s/server/${pair%%:*}
  example=${pair#*:}
  if [[ ! -f $file ]]; then
    echo "$file 파일이 없다. $example을 복사해 값을 채운다" >&2
    failed=1
    continue
  fi
  if [[ $(stat -c '%a %U' "$file") != "600 root" ]]; then
    echo "$file 파일은 root 소유에 권한 600이어야 한다" >&2
    failed=1
  fi
  # 따옴표, $, 공백은 kustomize(글자 그대로)와 compose(해석)가 다르게 읽고, 따옴표와 역슬래시는 mysql-init.sh의 SQL을 깬다
  for key in $(grep -oE '^[A-Z0-9_]+' "$example"); do
    if ! grep -qE "^$key=[^\"'\`\$\\\\[:space:]#]+\$" "$file"; then
      echo "$file의 $key가 비어 있거나 쓸 수 없는 글자(공백, 따옴표, \$, 역슬래시, #)가 있다" >&2
      failed=1
    fi
  done
done
exit $failed
