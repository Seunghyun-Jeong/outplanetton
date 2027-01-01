# 로컬(deploy.sh)과 서버(server/apply.sh)의 배포에서 같은 부분. source해서 쓰고, 그 전에 배열 KUBECTL을 정한다

APPS=(sns-app notification-app dm-app frontend)
NGF_VERSION=2.9.2
NGF_RAW="https://raw.githubusercontent.com/nginx/nginx-gateway-fabric/v$NGF_VERSION/deploy"

# Gateway API와 NGF의 CRD가 있어야 overlay의 apply -k가 gateway.yaml을 만들 수 있다.
# CRD는 커서 client-side apply의 annotation 한도를 넘는다. SnippetsFilter는 기본 설치에서 꺼져 있어 snippets 쪽을 쓴다
install_gateway() {
  "${KUBECTL[@]}" kustomize "https://github.com/nginx/nginx-gateway-fabric/config/crd/gateway-api/standard?ref=v$NGF_VERSION" \
    | "${KUBECTL[@]}" apply --server-side -f -
  "${KUBECTL[@]}" apply --server-side -f "$NGF_RAW/crds.yaml"
  "${KUBECTL[@]}" apply -f "$NGF_RAW/snippets/deploy.yaml"
  "${KUBECTL[@]}" -n nginx-gateway rollout status deployment/nginx-gateway --timeout=5m
}

# 인자: overlay 폴더
deploy_apps() {
  # 태그가 같으면 apply만으로는 파드가 바뀌지 않는다. 이미 있던 앱의 Deployment는 다시 띄운다
  # (같은 네임스페이스에 NGF가 만든 nginx Deployment도 있어 이름으로 고른다)
  local existing deployment app
  existing=$("${KUBECTL[@]}" -n sns get deployment "${APPS[@]}" --ignore-not-found -o name)
  "${KUBECTL[@]}" apply -k "$1"
  for deployment in $existing; do
    "${KUBECTL[@]}" -n sns rollout restart "$deployment"
  done
  for app in "${APPS[@]}"; do
    "${KUBECTL[@]}" -n sns rollout status "deployment/$app" --timeout=10m
  done
  "${KUBECTL[@]}" -n sns wait --for=condition=Programmed gateway/sns --timeout=5m
}
