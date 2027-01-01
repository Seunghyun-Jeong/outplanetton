# 저장소 루트를 빌드 컨텍스트로 쓴다. dist는 맥에서 만든 것을 그대로 넣는다(k8s/deploy.sh)
# 이미지 태그는 docker-compose.yml의 frontend와 같게 둔다
FROM nginxinc/nginx-unprivileged:1.30.6-alpine
COPY frontend/nginx.conf /etc/nginx/conf.d/default.conf
COPY frontend/dist /usr/share/nginx/html
# runAsNonRoot는 이름으로는 root인지 알 수 없어 숫자 UID여야 한다
USER 101
