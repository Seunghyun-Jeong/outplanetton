#!/usr/bin/env bash
# 서버에서 root로 실행한다(k8s/deploy.sh가 ssh로 부른다). 앱 이미지는 먼저 k3s에 넣어 둬야 한다
set -euo pipefail
cd "$(dirname "$0")/../.."

bash k8s/server/check-env.sh
bash k8s/server/compose.sh up -d

# 백업과 파드 로그 정리. 뒤의 배포가 실패해도 돌아야 해서 앞에 둔다
install -m 0644 k8s/server/systemd/* /etc/systemd/system/
systemctl daemon-reload
systemctl enable --now sns-backup.timer sns-pod-log-cleanup.timer

KUBECTL=(k3s kubectl)
source k8s/cluster.sh
install_gateway

# Gateway API의 CRD는 cert-manager가 뜨기 전에 있어야 해서 install_gateway 뒤에 둔다
"${KUBECTL[@]}" apply --server-side -k k8s/server/cert-manager
for name in cert-manager cert-manager-cainjector cert-manager-webhook; do
  "${KUBECTL[@]}" -n cert-manager rollout status "deployment/$name" --timeout=5m
done
# rollout이 끝나도 webhook의 CA가 주입되기 전까지는 Issuer를 만들 수 없다
webhook_ready() {
  "${KUBECTL[@]}" apply --dry-run=server -f - >/dev/null <<'YAML'
apiVersion: cert-manager.io/v1
kind: Issuer
metadata:
  name: webhook-check
  namespace: default
spec:
  selfSigned: {}
YAML
}
for attempt in {1..30}; do
  webhook_ready 2>/dev/null && break
  if [[ $attempt == 30 ]]; then webhook_ready; fi
  sleep 2
done

deploy_apps k8s/server
# 인증서 이름은 Gateway가 가리키는 Secret 이름이고, cert-manager가 Gateway를 보고 만든다
"${KUBECTL[@]}" -n sns wait --for=create certificate/sns-tls --timeout=1m
"${KUBECTL[@]}" -n sns wait --for=condition=Ready certificate/sns-tls --timeout=5m
