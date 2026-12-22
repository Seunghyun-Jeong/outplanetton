#!/usr/bin/env bash
# 두 앱을 빌드해 minikube(프로필 sns)에 배포한다. docker compose up -d와 측정용 MySQL(3307)이 떠 있어야 한다
set -euo pipefail
cd "$(dirname "$0")/.."

if [[ ! -f k8s/secrets.env ]]; then
  echo "k8s/secrets.env가 없다. k8s/secrets.env.example을 복사해 값을 채운 뒤 다시 실행한다" >&2
  exit 1
fi

APPS=(sns-app notification-app)
kubectl=(kubectl --context sns -n sns)

# 둘 다 끝날 때까지 기다리고, 하나라도 실패하면 멈춘다
both() {
  local pids=() failed=0 app pid
  for app in "${APPS[@]}"; do
    "$@" "$app" &
    pids+=($!)
  done
  for pid in "${pids[@]}"; do
    wait "$pid" || failed=1
  done
  return $failed
}

build_image() { docker build -q --build-arg "APP=$1" -t "$1:local" . ; }
load_image() { minikube -p sns image load "$1:local" ; }

./gradlew :sns-app:bootJar :notification-app:bootJar --parallel --max-workers=2 -q
both build_image
both load_image

# 태그가 같으면 apply만으로는 파드가 바뀌지 않는다. 이미 있던 Deployment는 다시 띄운다
existing=$("${kubectl[@]}" get deployment -o name)
kubectl --context sns apply -k k8s
for deployment in $existing; do
  "${kubectl[@]}" rollout restart "$deployment"
done
for app in "${APPS[@]}"; do
  "${kubectl[@]}" rollout status "deployment/$app" --timeout=5m
done
