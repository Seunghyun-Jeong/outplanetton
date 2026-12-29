#!/usr/bin/env bash
# 새 Ubuntu 24.04 ARM 서버를 준비한다. root로 실행하고, 다시 실행해도 된다. 다른 파일이 필요 없어 ssh로 바로 돌릴 수 있다:
#   ssh <호스트> sudo bash -s < k8s/server/setup.sh               전부
#   ssh <호스트> sudo bash -s -- install < k8s/server/setup.sh    방화벽을 빼고
#   ssh <호스트> sudo bash -s -- firewall < k8s/server/setup.sh   방화벽만
set -euo pipefail

K3S_VERSION=v1.37.4+k3s1

install_packages() {
  export DEBIAN_FRONTEND=noninteractive
  apt-get update -q
  # git: kubectl kustomize가 NGF의 CRD를 저장소 주소로 받는다
  apt-get install -yq ca-certificates curl git rsync ufw

  # Ubuntu의 docker.io 대신 Docker 공식 저장소를 쓴다. compose의 !override는 2.24.4부터 된다
  install -m 0755 -d /etc/apt/keyrings
  curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
  chmod a+r /etc/apt/keyrings/docker.asc
  . /etc/os-release
  echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/ubuntu $VERSION_CODENAME stable" \
    > /etc/apt/sources.list.d/docker.list
  apt-get update -q
  # 기본 json-file 드라이버는 컨테이너 로그에 크기 제한이 없다. 설치 전에 두면 Docker를 다시 시작할 일이 없다
  install -m 0755 -d /etc/docker
  cat > /etc/docker/daemon.json <<'JSON'
{"log-driver": "local", "log-opts": {"max-size": "10m", "max-file": "3"}}
JSON
  apt-get install -yq docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
}

install_k3s() {
  install -m 0755 -d /etc/rancher/k3s
  # traefik, gateway-api-crd: 앞단은 NGF이고, Gateway API CRD는 NGF 버전에 맞는 것을 배포 때 설치한다.
  # node-external-ip는 넣지 않는다. NAT 뒤의 서버에 넣으면 클라이언트 IP가 남지 않는다(k3s 문서).
  # nodeport-addresses: externalTrafficPolicy가 Local인 ServiceLB는 NodePort가 없으면 동작하지 않는다.
  # NodePort는 ufw를 거치지 않아, 할당은 남기고 외부 주소에서만 닫는다.
  # container-log: 접속 로그 원본에는 마스킹하지 않은 IP가 있는데 쿠버네티스는 크기로만 회전한다. 작게 끊어
  # 14일 지난 것을 지울 수 있게 한다(systemd/sns-pod-log-cleanup.service)
  cat > /etc/rancher/k3s/config.yaml <<'YAML'
disable:
  - traefik
  - gateway-api-crd
secrets-encryption: true
kube-proxy-arg:
  - nodeport-addresses=127.0.0.0/8
kubelet-arg:
  - container-log-max-size=1Mi
  - container-log-max-files=5
YAML
  curl -sfL https://get.k3s.io | INSTALL_K3S_VERSION=$K3S_VERSION sh -
  # 설치 스크립트는 config.yaml만 바뀌면 k3s를 다시 시작하지 않는다
  systemctl restart k3s
}

# Docker가 연 포트와 k3s의 LoadBalancer, NodePort는 ufw를 거치지 않는다. 그쪽은 바인딩 주소, 매니페스트, k3s 설정으로 좁힌다
enable_firewall() {
  ufw default deny incoming
  ufw default allow outgoing
  # SSH를 먼저 허용하고 켠다. 순서가 바뀌면 접속이 끊긴다
  ufw allow 22/tcp
  ufw allow 80/tcp
  ufw allow 443/tcp
  # k3s의 파드와 Service 대역
  ufw allow from 10.42.0.0/16
  ufw allow from 10.43.0.0/16
  ufw --force enable
}

if [[ $EUID -ne 0 ]]; then
  echo 'root로 실행한다' >&2
  exit 1
fi
case ${1:-all} in
  install) install_packages; install_k3s ;;
  firewall) enable_firewall ;;
  all) install_packages; install_k3s; enable_firewall ;;
  *) echo '사용법: setup.sh [install|firewall]' >&2; exit 1 ;;
esac
