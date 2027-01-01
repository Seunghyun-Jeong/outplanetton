#!/usr/bin/env bash
# 앱 세 개와 React 화면(frontend)을 빌드해 배포한다.
#   k8s/deploy.sh          로컬 minikube(프로필 sns). docker compose up -d와 측정용 MySQL(3307)이 떠 있어야 한다
#   k8s/deploy.sh <호스트>  공개 서버의 k3s. 호스트는 ssh config의 이름이고 sudo를 비밀번호 없이 쓸 수 있어야 한다.
#                          처음이면 server/setup.sh를 먼저 돌린다
set -euo pipefail
cd "$(dirname "$0")/.."
source k8s/cluster.sh
host=${1:-}

if [[ -z $host ]]; then
  for file in k8s/local/secrets.env k8s/local/dm-secrets.env; do
    if [[ ! -f $file ]]; then
      echo "$file 파일이 없다. k8s/$(basename "$file").example을 복사해 값을 채운 뒤 다시 실행한다" >&2
      exit 1
    fi
  done
  load='minikube -p sns image load "$1:local"'
else
  # 맥의 비밀값 파일(*.env)은 보내지 않는다. --delete가 없어 서버의 비밀값 파일은 그대로 남는다
  rsync -rlt --rsync-path='sudo rsync' --exclude='*.env' --exclude=.DS_Store \
    k8s logging docker-compose.yml docker-compose.server.yml "$host:/opt/sns/"
  # 빌드가 끝난 뒤에야 실패하지 않게 서버의 env 파일을 먼저 본다
  ssh "$host" sudo bash /opt/sns/k8s/server/check-env.sh
  load="docker save \"\$1:local\" | ssh $(printf '%q' "$host") sudo k3s ctr images import -"
fi

(cd frontend && npm ci --no-audit --no-fund && npm run build)
./gradlew :sns-app:bootJar :notification-app:bootJar :dm-app:bootJar --parallel --max-workers=2 -q
# CPU를 다 쓰지 않게 두 개씩 한다. 하나라도 실패하면 xargs가 실패로 끝나 여기서 멈춘다.
# 서버는 ARM이고, ctr은 빌드 증명(provenance)이 붙은 이미지를 못 넣을 수 있어 뺀다
printf '%s\n' "${APPS[@]}" | xargs -P 2 -I{} bash -c \
  "set -o pipefail; if [[ \$1 == frontend ]]; then dockerfile=frontend/Dockerfile; else dockerfile=Dockerfile; fi; docker build -q --platform linux/arm64 --provenance=false -f \$dockerfile --build-arg APP=\"\$1\" -t \"\$1:local\" . && $load" _ {}

if [[ -z $host ]]; then
  KUBECTL=(kubectl --context sns)
  install_gateway
  deploy_apps k8s/local
else
  ssh "$host" sudo bash /opt/sns/k8s/server/apply.sh
fi
