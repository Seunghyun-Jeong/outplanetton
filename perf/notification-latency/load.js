// 받는 사람 200명이 WebSocket으로 접속해 있고, 좋아요 누르는 사람 200명이 그들의 글에 좋아요를 누른다.
// 도착률 기반(constant-arrival-rate)이라 서버가 느려져도 요청 속도를 줄이지 않는다. 처리가 밀리면 그대로 지연으로 드러난다.
// 같은 (사용자, 글) 쌍을 두 번 누르지 않는다. 두 번째는 알림이 생기지 않고, 옛 토글 버전에서는 취소 이벤트까지 섞인다.
//
// 환경 변수(run.sh가 넘긴다)
//   BASE_URL      앱 주소. 로그인과 받는 사람의 WebSocket 접속이 여기로 간다
//   LIKE_URL      좋아요를 보낼 앱 주소 (기본 BASE_URL). 서버가 두 대일 때 다른 서버를 적으면
//                 받는 사람이 접속한 서버와 좋아요를 처리한 서버가 달라 모든 푸시가 서버를 건너간다
//   LIKE_METHOD   좋아요 요청의 HTTP 메서드. 지금 코드는 PUT, 옛 커밋은 POST(토글)
//   BASE_RPS      평소 초당 좋아요 수 (기본 30)
//   BASE_SECONDS  평소 부하를 거는 시간 (기본 300)
//   SPIKE_RPS     몰릴 때 더하는 초당 좋아요 수 (기본 300)
//   SPIKE_START   좋아요 시작 기준 몰림 시작 시각, 초 (기본 150)
//   SPIKE_SECONDS 몰리는 시간 (기본 30)
//   SUMMARY_PATH  요약 JSON을 쓸 파일
import http from 'k6/http';
import ws from 'k6/ws';
import exec from 'k6/execution';
import { Counter } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL;
const LIKE_URL = __ENV.LIKE_URL || BASE_URL;
const LIKE_METHOD = __ENV.LIKE_METHOD;
if (!LIKE_METHOD) throw new Error('LIKE_METHOD 환경 변수가 없습니다(run.sh가 넘긴다)');
const BASE_RPS = Number(__ENV.BASE_RPS || 30);
const BASE_SECONDS = Number(__ENV.BASE_SECONDS || 300);
const SPIKE_RPS = Number(__ENV.SPIKE_RPS || 300);
const SPIKE_START = Number(__ENV.SPIKE_START || 150);
const SPIKE_SECONDS = Number(__ENV.SPIKE_SECONDS || 30);

const USERS = 200;
const PASSWORD = 'Perf1234!';

// 받는 사람이 먼저 접속해 있도록 좋아요는 늦게 시작한다
const LIKE_START_SECONDS = 15;
// 좋아요가 끝난 뒤 밀린 알림이 마저 도착하는 동안 소켓을 유지한다
const DRAIN_SECONDS = 60;
// (사용자, 글) 쌍 번호. 평소 쪽이 0부터 쓰고 몰림 쪽이 그 다음 번호부터 쓴다.
// 도착률 실행기는 예정보다 한두 건 더 시작하기도 해서 겹치지 않게 여유를 둔다(겹치면 좋아요 취소가 섞인다).
// 시드의 글 수(20,000)가 평소 + 여유 + 몰림 건수보다 커야 한다
const BASE_TOTAL = BASE_RPS * BASE_SECONDS + 100;

const likesOk = new Counter('likes_ok');
const likesFailed = new Counter('likes_failed');
const pushesReceived = new Counter('pushes_received');
// 본 앱이 같은 사람의 배지 신호를 합치면 푸시 수는 알림 수보다 적다. 측정 중에는 읽음 처리를 하지 않아 숫자가 늘기만
// 하므로, 사람마다 마지막으로 받은 숫자의 합이 알림 수와 같으면 모두의 마지막 배지가 맞다
const lastBadgeSum = new Counter('last_badge_sum');

export const options = {
  setupTimeout: '180s',
  scenarios: {
    receivers: {
      executor: 'shared-iterations',   // 200번을 200 VU가 한 번씩. 반복 번호가 받는 사람 번호가 된다
      vus: USERS,
      iterations: USERS,
      maxDuration: `${LIKE_START_SECONDS + BASE_SECONDS + DRAIN_SECONDS + 30}s`,
      exec: 'receive',
    },
    base: {
      executor: 'constant-arrival-rate',
      rate: BASE_RPS,
      timeUnit: '1s',
      duration: `${BASE_SECONDS}s`,
      startTime: `${LIKE_START_SECONDS}s`,
      preAllocatedVUs: 50,
      maxVUs: 400,
      exec: 'likeBase',
    },
    spike: {
      executor: 'constant-arrival-rate',
      rate: SPIKE_RPS,
      timeUnit: '1s',
      duration: `${SPIKE_SECONDS}s`,
      startTime: `${LIKE_START_SECONDS + SPIKE_START}s`,
      preAllocatedVUs: 100,
      maxVUs: 400,
      exec: 'likeSpike',
    },
  },
};

function username(prefix, i) {
  return `${prefix}${String(i + 1).padStart(3, '0')}`;
}

function login(name) {
  const res = http.post(`${BASE_URL}/api/users/login`,
    JSON.stringify({ username: name, password: PASSWORD }),
    { headers: { 'Content-Type': 'application/json' } });
  if (res.status !== 200) {
    throw new Error(`로그인 실패 ${name}: ${res.status} ${res.body}`);
  }
  return res.cookies.JWT_TOKEN[0].value;
}

// 로그인은 bcrypt라 무겁다. 부하 시간에 섞이지 않도록 미리 해 두고 토큰만 VU에 나눠 준다
export function setup() {
  const tokens = { receivers: [], likers: [] };
  for (let i = 0; i < USERS; i++) {
    tokens.receivers.push(login(username('r', i)));
    tokens.likers.push(login(username('l', i)));
  }
  // 이 시각 + LIKE_START_SECONDS가 첫 좋아요 시각이다. run.sh가 로그에서 읽는다
  console.log(`LOAD_T0_EPOCH_MS=${Date.now()}`);
  return tokens;
}

export function receive(tokens) {
  // VU 번호는 시나리오 사이에 섞여 같은 사람이 두 번 접속할 수 있어서 반복 번호를 쓴다
  const token = tokens.receivers[exec.scenario.iterationInTest];
  const holdMs = (LIKE_START_SECONDS + BASE_SECONDS + DRAIN_SECONDS) * 1000;
  let lastBadge = 0;
  ws.connect(`${BASE_URL.replace('http', 'ws')}/ws`, { headers: { Cookie: `JWT_TOKEN=${token}` } }, (socket) => {
    socket.on('message', (data) => {
      // 서버가 30초마다 ping을 보내고 90초 안에 pong이 없으면 연결을 끊는다
      if (data.includes('"ping"')) {
        socket.send('{"type":"pong"}');
      } else if (data.includes('noti-badge')) {
        pushesReceived.add(1);
        lastBadge = JSON.parse(data).count;
      }
    });
    socket.setTimeout(() => socket.close(), holdMs);
  });
  // connect는 소켓이 닫힌 뒤에 돌아온다
  lastBadgeSum.add(lastBadge);
}

// 각 VU는 쿠키 보관함(jar)을 따로 쓰니 요청마다 토큰을 헤더로 직접 실어 보낸다
const emptyJar = new http.CookieJar();

function like(tokens, pairIndex) {
  const liker = (pairIndex * 37) % USERS;   // 37과 200이 서로소라 200명이 고르게 돈다
  const postId = pairIndex + 1;
  const res = http.request(LIKE_METHOD, `${LIKE_URL}/api/posts/${postId}/like`, null, {
    headers: { Cookie: `JWT_TOKEN=${tokens.likers[liker]}` },
    jar: emptyJar,
    tags: { name: 'like' },
  });
  if (res.status === 200 && res.json('liked') === true) {
    likesOk.add(1);
  } else {
    likesFailed.add(1);
  }
}

// iterationInTest는 시나리오 안에서 VU와 상관없이 겹치지 않는 번호다
export function likeBase(tokens) {
  like(tokens, exec.scenario.iterationInTest);
}

export function likeSpike(tokens) {
  like(tokens, BASE_TOTAL + exec.scenario.iterationInTest);
}

export function handleSummary(data) {
  return { [__ENV.SUMMARY_PATH]: JSON.stringify(data, null, 2) };
}
