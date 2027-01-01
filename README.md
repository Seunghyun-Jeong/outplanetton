# outplanetton

내 일상을 우주에 뿌리면 별이 되고, 다른 사람은 우주를 떠돌며 그 별들을 구경하는 사진 SNS입니다. 팔로우, 좋아요(별), 댓글, DM으로 소통합니다.

메인, 알림, DM 세 서비스로 나눈 MSA 구조이고, 쿠버네티스에 배포할 수 있습니다.

## 화면

| 피드 | 게시글 상세 |
|---|---|
| ![피드](docs/images/feed.jpg) | ![게시글 상세](docs/images/post-detail.jpg) |

| 프로필 | DM |
|---|---|
| ![프로필](docs/images/profile.jpg) | ![DM](docs/images/chat.jpg) |

## 아키텍처

```mermaid
flowchart TD
    B[브라우저] --> G[리버스 프록시<br>nginx, Gateway API]
    G -->|페이지, API, WebSocket| SNS[메인 서비스<br>sns-app]
    G -->|/api/chats| DM[DM 서비스<br>dm-app]
    SNS -->|HTTP<br>알림 조회| NOTI[알림 서비스<br>notification-app]
    SNS -->|알림, 회원, 차단 이벤트| K[[Kafka]]
    K -->|알림 이벤트| NOTI
    K -->|회원, 차단 이벤트| DM
    SNS --> SDB[(sns_db<br>오브젝트 스토리지)]
    NOTI --> NDB[(sns_notification)]
    DM --> DDB[(sns_dm)]
```

| 모듈 | 담당 기능 | 저장소 | 서비스 간 통신 |
|---|---|---|---|
| `sns-app` | 화면, 회원, 게시물, 댓글, 팔로우, 인증, WebSocket | `sns_db`, S3 호환 오브젝트 스토리지 | Kafka로 이벤트 발행, 알림 조회는 HTTP |
| `notification-app` | 알림 저장과 조회 | `sns_notification` | 알림 이벤트 구독 |
| `dm-app` | 대화방과 메시지 | `sns_dm` | 회원, 차단 이벤트를 구독해 회원 정보와 차단 관계 복제본 유지 |
| `messages` | 이벤트 스키마, 토큰 검증, 에러 응답 | | 세 서비스가 쓰는 공통 모듈 |

- **분리한 이유**: 부하와 장애를 서비스별로 격리하고 따로 배포하기 위해서입니다. 알림이나 DM 서비스가 다운돼도 피드와 좋아요는 정상 동작하고, 그동안 쌓인 이벤트는 서비스가 복구되면 처리됩니다.
- **DB 분리**: 서비스마다 스키마를 나누고, 알림과 DM 서비스의 DB 계정에는 자기 스키마 권한만 줬습니다. DM 서비스는 메인 DB를 조회하지 않고 이벤트로 동기화한 복제본을 씁니다.
- **인증**: JWT 액세스 토큰을 RS256으로 서명합니다. 메인 서비스만 개인 키로 토큰을 발급하고, DM 서비스는 공개 키로 검증만 합니다.

### 알림 처리 흐름

```mermaid
flowchart LR
    A[좋아요, 댓글,<br>팔로우] -->|같은 트랜잭션| O[(Outbox)]
    O -->|Outbox 릴레이| K[[Kafka]]
    K --> N[알림 서비스<br>저장]
    N -->|배지 갱신 메시지| R[[Redis pub/sub]]
    R --> W[메인 서비스<br>WebSocket]
    W --> B[브라우저]
```

- 좋아요나 댓글을 저장하는 트랜잭션에서 이벤트도 Outbox 테이블에 함께 저장합니다. 커밋 직후 서버가 다운돼도 알림이 유실되지 않습니다.
- 컨슈머는 중복 이벤트를 멱등하게 처리하고 순서가 뒤바뀌어 늦게 도착한 좋아요, 팔로우 이벤트는 무시합니다. 재시도해도 실패한 이벤트는 DLT로 보냅니다.
- 서버가 여러 대여도 실시간 푸시가 동작하도록 Redis pub/sub으로 모든 서버에 메시지를 브로드캐스트하고, 수신자의 WebSocket 세션이 있는 서버가 푸시합니다. DM도 같은 방식입니다.

### 추천 피드

- 홈에는 팔로잉 글 2개마다 추천 글 1개를 섞습니다. 추천 글은 비슷한 사용자의 좋아요, 자주 좋아요한 해시태그, 최근 인기글에서 후보를 뽑아 순위를 합칩니다.
- 추천 목록은 Redis에 저장해 스크롤하는 동안 순서가 바뀌거나 글이 중복되지 않습니다. Redis가 다운되면 최신순 피드를 보여 줍니다.

### 로그 수집

- nginx가 발급한 요청 ID를 Kafka 이벤트와 각 서비스 로그까지 전달해, ID 하나로 요청의 처리 과정을 검색할 수 있습니다.
- 로그는 Filebeat, Logstash, Elasticsearch를 거쳐 Kibana에서 조회합니다. nginx 로그의 IP는 마스킹하고 쿼리 문자열은 제거합니다.

### 쿠버네티스 배포

```mermaid
flowchart TD
    B[브라우저] --> GW
    subgraph K8S[쿠버네티스 클러스터]
        GW[Gateway API<br>NGINX Gateway Fabric]
        GW --> S[메인 서비스<br>파드 2개]
        GW -->|/api/chats| D[DM 서비스<br>파드 1개]
        S --> N[알림 서비스<br>파드 1개]
    end
    K8S --> EXT[(클러스터 외부 Docker<br>MySQL, Kafka, Redis, SeaweedFS)]
```

- NetworkPolicy로 알림 서비스는 메인 서비스 파드에서만, DM 서비스는 Gateway에서만 접근할 수 있게 제한했습니다.
- 메인 서비스를 롤링 업데이트하는 62초 동안 메인 페이지로 요청 2,605건을 보냈고 모두 200으로 응답했습니다(동시 요청 4개, 8코어 Mac).

## 동시성 제어

- **좋아요**: 한 사용자가 같은 글에 동시 요청 8개를 보내면 8행이 저장되던 문제를 유니크 제약과 회원 행 잠금으로 해결해 1행만 저장합니다.
- **팔로우**: 내 회원 행만 잠그면 서로 팔로우할 때 데드락이 발생해, 두 회원 행을 id 순서로 잠갔습니다. 서로 팔로우와 취소를 반복하는 SQL 3,000건을 실행했을 때 데드락이 749건에서 0건으로 줄었습니다(MySQL 8.4).
- **리프레시 토큰**: 동시에 재발급을 요청해도 조건부 `UPDATE`로 한 요청만 새 토큰을 발급합니다.
- 좋아요와 팔로우의 동시 요청은 Testcontainers로 띄운 MySQL에서 테스트합니다.

## 성능 개선

| 대상 | 개선 전 | 개선 후 | 측정 조건 |
|---|---|---|---|
| 피드 300건 조회(N+1 제거) | 쿼리 921회, 302.90ms | 쿼리 5회, 3.71ms | H2, 100회 중앙값 |
| 전체 피드 첫 페이지(인덱스 추가) | 284ms | 0.07ms | MySQL `EXPLAIN ANALYZE`, 게시글 30만 건, 7회 중앙값 |
| 안 읽은 DM 수 조회(인덱스 추가) | 83.7ms | 1.05ms | MySQL `EXPLAIN ANALYZE`, 메시지 60만 건, 7회 중앙값 |
| 댓글 1,000개인 게시글 상세(댓글 페이지네이션) | 45ms, 1.9MB | 4ms, 38KB | H2, 100회 중앙값 |
| 좋아요가 몰릴 때 알림 저장 지연 p95(쿼리 배치 처리) | 약 15초 | 약 2초 | MySQL 8.4, 좋아요를 30초 동안 초당 30건에서 330건으로 늘림, 3회 중앙값 |

- 최신순 목록 조회에는 OFFSET 대신 `(createdAt, id)`를 커서로 쓰는 커서 기반 페이지네이션을 적용했습니다. 뒤쪽 페이지에서도 앞의 행을 읽고 버리지 않습니다.
- 데이터가 늘어도 쿼리 수가 일정한지 Hibernate Statistics로 검증하는 테스트를 뒀습니다.

## 주요 기능

- **회원**: 가입, 로그인, 프로필, 팔로우, 차단. 로그인에 반복해서 실패하면 10분 동안 시도 제한
- **인증**: 액세스, 리프레시 토큰은 HttpOnly 쿠키로 전달하고 리프레시 토큰에는 rotation 적용. 비밀번호를 변경하면 다른 기기는 모두 로그아웃
- **탈퇴**: 요청 즉시 계정과 글을 숨기고 30일 뒤 삭제. 그 전에 로그인하면 취소 가능
- **피드**: 홈(팔로잉 글과 추천 글), 팔로잉, 해시태그
- **게시물**: 사진 업로드, 댓글과 답글, 좋아요, 멘션, 글 저장(북마크)
- **알림**: 팔로우, 좋아요, 댓글, 멘션 알림과 실시간 배지
- **DM**: 1:1 채팅, 읽음 표시, 안 읽은 수
- **검색**: 사용자, 해시태그, 해시태그가 달린 게시글. 검색어를 입력하기 전에는 추천 글 표시
- **신고, 관리자**: 사용자 신고, 신고 처리, 계정 정지와 해제

## 기술 스택

| 구분 | 기술 |
|---|---|
| 백엔드 | Java 21, Spring Boot 3.4, Spring Data JPA, Spring Security, WebSocket |
| 프론트엔드 | React, TypeScript, Vite, TanStack Query(로그인, 가입, 비밀번호 변경, DM 화면), Thymeleaf, JavaScript |
| 데이터 | MySQL, Redis, SeaweedFS(S3 호환) |
| 메시징 | Kafka, Transactional Outbox, ShedLock |
| 인프라 | Docker Compose, Kubernetes(minikube, Kustomize), Gateway API, nginx |
| 로그 수집 | Filebeat, Logstash, Elasticsearch, Kibana |
| 모니터링, 부하 테스트 | Micrometer, Prometheus, k6 |
| 테스트 | JUnit 5, Mockito, Testcontainers, `@EmbeddedKafka`, H2, Vitest |

## 실행 방법

### 로컬에서 실행

Java 21, Node.js 24, Docker, MySQL 8 이상(`localhost:3306`)이 필요합니다.

1. 저장소를 받습니다.
   ```bash
   git clone https://github.com/Seunghyun-Jeong/outplanetton.git
   cd outplanetton
   ```
2. MySQL에 스키마와 서비스별 계정을 생성합니다. 테이블은 서비스가 처음 실행될 때 만들어집니다.
   ```sql
   CREATE DATABASE sns_db CHARACTER SET utf8mb4;
   CREATE DATABASE sns_notification CHARACTER SET utf8mb4;
   CREATE DATABASE sns_dm CHARACTER SET utf8mb4;

   CREATE USER 'sns'@'%' IDENTIFIED BY '<비밀번호>';
   GRANT ALL PRIVILEGES ON sns_db.* TO 'sns'@'%';
   CREATE USER 'sns_notification'@'%' IDENTIFIED BY '<비밀번호>';
   GRANT ALL PRIVILEGES ON sns_notification.* TO 'sns_notification'@'%';
   CREATE USER 'sns_dm'@'%' IDENTIFIED BY '<비밀번호>';
   GRANT ALL PRIVILEGES ON sns_dm.* TO 'sns_dm'@'%';
   ```
3. 환경 설정 파일을 만들고 값을 채웁니다. 이 파일은 git에 포함되지 않습니다.
   ```bash
   cp secrets.properties.example secrets.properties
   ```

   | 키 | 값 |
   |---|---|
   | `DB_USERNAME`, `DB_PASSWORD` | `sns` 계정 |
   | `NOTIFICATION_DB_USERNAME`, `NOTIFICATION_DB_PASSWORD` | `sns_notification` 계정 |
   | `DM_DB_USERNAME`, `DM_DB_PASSWORD` | `sns_dm` 계정 |
   | `JWT_PRIVATE_KEY` | 파일 주석에 있는 `openssl` 명령어로 생성 |
   | `JWT_PUBLIC_KEY` | `JWT_PRIVATE_KEY`를 저장한 뒤 파일 주석에 있는 명령어로 추출 |
4. React 화면을 빌드하고 Kafka, Redis, SeaweedFS, nginx를 실행합니다. Kafka 토픽과 사진 버킷도 함께 생성됩니다.
   ```bash
   (cd frontend && npm ci && npm run build)
   docker compose up -d
   ```
5. 세 서비스를 한 번에 실행합니다.
   ```bash
   ./gradlew bootRun --parallel
   ```
6. `http://localhost:8000`에 접속해 회원가입합니다. `8080`은 nginx를 거치지 않아 로그인, 가입, 비밀번호 변경 화면과 DM이 동작하지 않습니다.

관리자 화면(`/admin/reports`)은 권한을 바꾼 계정으로 들어갈 수 있습니다.

```sql
UPDATE sns_db.user SET role = 'ADMIN' WHERE username = '<닉네임>';
```

로그 수집은 필요할 때만 따로 실행합니다. 메모리를 최대 약 3.7GB 사용합니다. `http://localhost:5601`에서 `elastic` 계정으로 로그인하고, 비밀번호는 `docker-compose.yml`에 있는 기본값을 씁니다.

```bash
docker compose --profile logs up -d
```

종료할 때는 `bootRun`을 `Ctrl+C`로 멈추고 `docker compose --profile logs down`을 실행합니다. 업로드한 사진은 Docker 볼륨에 남습니다.

### 테스트

Docker가 실행 중이어야 하고, JavaScript 테스트에는 Node.js가 필요합니다. 테스트는 별도 DB를 사용해 `sns_db`에 영향을 주지 않습니다.

```bash
./gradlew test
node --test sns-app/src/test/js/*.test.js
(cd frontend && npm test)
```

### 쿠버네티스에서 실행

Java 21, Docker, minikube 1.39, kubectl, Node.js가 필요합니다. `bootRun`으로 실행한 서비스는 같은 Kafka 컨슈머 그룹을 쓰므로 먼저 종료합니다.

1. Kafka, Redis, SeaweedFS와 쿠버네티스용 MySQL(3307)을 실행합니다.
   ```bash
   docker compose up -d
   docker compose -p sns-perf -f perf/notification-latency/compose.yml up -d --wait mysql
   ```
2. 이 MySQL에 접속해 로컬 실행 2번의 SQL을 실행합니다. 이때 `sns_db`는 `sns_check`로 바꿉니다.
   ```bash
   docker compose -p sns-perf -f perf/notification-latency/compose.yml exec mysql mysql -uroot -pperf
   ```
3. 클러스터를 생성합니다(최초 1회).
   ```bash
   minikube start -p sns --driver=docker --cni=calico --cpus=4 --memory=4500 --ports=127.0.0.1:30080:30080
   ```
4. Secret 파일을 만들고 값을 채웁니다. DB 계정과 JWT 키는 로컬 실행과 같은 방식이고, `S3_ACCESS_KEY`와 `S3_SECRET_KEY`는 `docker-compose.yml`에 있는 값을 씁니다.
   ```bash
   cp k8s/secrets.env.example k8s/local/secrets.env
   cp k8s/dm-secrets.env.example k8s/local/dm-secrets.env
   ```
5. 이미지를 빌드해 배포하고, 서비스가 정상 동작하는지 확인합니다.
   ```bash
   k8s/deploy.sh
   node k8s/verify.mjs
   ```
6. `http://127.0.0.1:30080`으로 접속합니다. 종료할 때는 `minikube stop -p sns`를 실행합니다.
