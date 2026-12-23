#!/usr/bin/env bash
# 앱 세 개를 빌드해 minikube(프로필 sns)에 배포한다. docker compose up -d와 측정용 MySQL(3307)이 떠 있어야 한다
set -euo pipefail
cd "$(dirname "$0")/.."

for file in k8s/secrets.env k8s/dm-secrets.env; do
  if [[ ! -f $file ]]; then
    echo "$file 파일이 없다. $file.example을 복사해 값을 채운 뒤 다시 실행한다" >&2
    exit 1
  fi
done

APPS=(sns-app notification-app dm-app)
NGF_VERSION=2.9.2
NGF_RAW="https://raw.githubusercontent.com/nginx/nginx-gateway-fabric/v$NGF_VERSION/deploy"
kubectl=(kubectl --context sns -n sns)

./gradlew :sns-app:bootJar :notification-app:bootJar :dm-app:bootJar --parallel --max-workers=2 -q
# CPU를 다 쓰지 않게 두 개씩 한다. 하나라도 실패하면 xargs가 실패로 끝나 여기서 멈춘다
printf '%s\n' "${APPS[@]}" | xargs -P 2 -I{} sh -c \
  'docker build -q --build-arg APP={} -t {}:local . && minikube -p sns image load {}:local'

# Gateway API와 NGF의 CRD가 있어야 아래 apply -k가 gateway.yaml을 만들 수 있다.
# CRD는 커서 client-side apply의 annotation 한도를 넘는다. SnippetsFilter는 기본 설치에서 꺼져 있어 snippets 쪽을 쓴다
kubectl kustomize "https://github.com/nginx/nginx-gateway-fabric/config/crd/gateway-api/standard?ref=v$NGF_VERSION" \
  | kubectl --context sns apply --server-side -f -
kubectl --context sns apply --server-side -f "$NGF_RAW/crds.yaml"
kubectl --context sns apply -f "$NGF_RAW/snippets/deploy.yaml"
kubectl --context sns -n nginx-gateway rollout status deployment/nginx-gateway --timeout=5m

# 태그가 같으면 apply만으로는 파드가 바뀌지 않는다. 이미 있던 앱의 Deployment는 다시 띄운다
# (같은 네임스페이스에 NGF가 만든 nginx Deployment도 있어 이름으로 고른다)
existing=$("${kubectl[@]}" get deployment "${APPS[@]}" --ignore-not-found -o name)
kubectl --context sns apply -k k8s
for deployment in $existing; do
  "${kubectl[@]}" rollout restart "$deployment"
done
for app in "${APPS[@]}"; do
  "${kubectl[@]}" rollout status "deployment/$app" --timeout=5m
done
"${kubectl[@]}" wait --for=condition=Programmed gateway/sns --timeout=5m
