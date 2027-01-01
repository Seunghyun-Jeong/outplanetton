# Spring Boot 앱들이 같이 쓴다(React 화면은 frontend/Dockerfile). 빌드 인자 APP에 모듈 이름(sns-app, notification-app, dm-app)을 준다.
# jar는 맥에서 만든 bootJar를 그대로 넣는다(k8s/deploy.sh)
FROM eclipse-temurin:21.0.13.1_2-jre-noble
ARG APP
WORKDIR /app
COPY ${APP}/build/libs/${APP}-*.jar app.jar
# runAsNonRoot는 이름으로는 root인지 알 수 없어 숫자 UID여야 한다
USER 10001
ENTRYPOINT ["java", "-jar", "app.jar"]
