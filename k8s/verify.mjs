// 쿠버네티스에 배포한 앱 세 개를 확인한다. 실행: node k8s/verify.mjs (k8s/deploy.sh 뒤에)
//   --context <kubectl 컨텍스트>   기본 sns(로컬 minikube)
//   --url <서비스 주소>            기본 http://127.0.0.1:30080. https면 리다이렉트, HSTS, 쿠키의 Secure도 본다
//   --client-ip <IP>              Gateway 접속 로그에 이 IP가 남는지도 본다
//   --no-stop                     앱을 0개로 줄이는 확인을 건너뛴다(공개한 뒤에는 서비스가 끊긴다)
// 테스트용 CA의 인증서는 NODE_EXTRA_CA_CERTS로 준다
import { execFile, spawn } from 'node:child_process';
import http from 'node:http';
import https from 'node:https';
import { connect } from 'node:net';
import { parseArgs, promisify } from 'node:util';

const exec = promisify(execFile);
const { values: options } = parseArgs({
  options: {
    context: { type: 'string', default: 'sns' },
    url: { type: 'string', default: 'http://127.0.0.1:30080' },
    'client-ip': { type: 'string' },
    'no-stop': { type: 'boolean', default: false },
  },
});
const KUBE = ['--context', options.context, '-n', 'sns'];
const SERVICE = new URL(options.url);
const GATEWAY_URL = SERVICE.origin;
const HTTPS = SERVICE.protocol === 'https:';
// 사진 호스트는 overlay의 규칙과 같다(local은 img.localhost, server는 img.<서비스 호스트>)
const PHOTO = new URL(SERVICE);
PHOTO.hostname = `img.${SERVICE.hostname === '127.0.0.1' ? 'localhost' : SERVICE.hostname}`;
const PASSWORD = 'Verify1!pw';
const PNG = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==', 'base64');

const startedAt = Date.now();
let failed = 0;

async function check(name, run) {
  try {
    const detail = await run();
    console.log(`통과  ${name}${detail ? ` (${detail})` : ''}`);
    return true;
  } catch (e) {
    failed++;
    console.log(`실패  ${name}: ${e.cause?.message ?? e.message}`);
    return false;
  }
}

function assert(condition, message) {
  if (!condition) throw new Error(message);
}

const kubectl = async (...args) => (await exec('kubectl', [...KUBE, ...args], { timeout: 90_000 })).stdout;

async function pods(app) {
  return JSON.parse(await kubectl('get', 'pods', '-l', `app=${app}`, '-o', 'json')).items;
}

const readyPods = async (app) => (await pods(app)).filter((pod) => !pod.metadata.deletionTimestamp
  && pod.status.conditions?.some((c) => c.type === 'Ready' && c.status === 'True'));

async function poll(what, timeoutMs, probe) {
  const deadline = Date.now() + timeoutMs;
  let lastError;
  while (Date.now() < deadline) {
    try {
      const result = await probe();
      if (result) return result;
    } catch (e) {
      lastError = e;
    }
    await new Promise((resolve) => setTimeout(resolve, 200));
  }
  throw new Error(`${timeoutMs / 1000}초 안에 ${what} 확인 안 됨${lastError ? ` (${lastError.message})` : ''}`);
}

function listening(host, port) {
  return new Promise((resolve) => {
    const socket = connect({ host, port });
    socket.setTimeout(1000, () => { socket.destroy(); resolve(false); });
    socket.on('connect', () => { socket.destroy(); resolve(true); });
    socket.on('error', () => resolve(false));
  });
}

const forwards = [];

function portForward(pod) {
  const child = spawn('kubectl', [...KUBE, 'port-forward', `pod/${pod}`, ':8080'], { stdio: ['ignore', 'pipe', 'pipe'] });
  forwards.push(child);
  return new Promise((resolve, reject) => {
    let output = '';
    const timer = setTimeout(() => reject(new Error(`port-forward 시작 안 됨: ${pod} ${output}`)), 10_000);
    const read = (chunk) => {
      output += chunk;
      const port = output.match(/Forwarding from 127\.0\.0\.1:(\d+)/)?.[1];
      if (port) {
        clearTimeout(timer);
        resolve(`http://127.0.0.1:${port}`);
      }
    };
    child.stdout.on('data', read);
    child.stderr.on('data', read);
    child.on('exit', () => { clearTimeout(timer); reject(new Error(`port-forward 종료됨: ${output}`)); });
  });
}

async function request(url, { user, expect = 200, ...options } = {}) {
  const headers = { ...options.headers, ...(user && { Cookie: user.cookie }) };
  const res = await fetch(url, { ...options, headers, redirect: 'manual', signal: AbortSignal.timeout(10_000) });
  const body = await res.text();
  assert([expect].flat().includes(res.status), `${options.method ?? 'GET'} ${new URL(url).pathname} → ${res.status} (기대 ${[expect].flat().join(' 또는 ')}) ${body.slice(0, 200)}`);
  return res.headers.get('content-type')?.includes('json') ? JSON.parse(body) : res;
}

const users = [];

async function createUser(origin, prefix) {
  const username = `${prefix}${Math.random().toString(36).slice(2, 10)}`;
  await request(`${origin}/api/users/signup`, {
    method: 'POST', body: new URLSearchParams({ username, password: PASSWORD }),
  });
  const res = await fetch(`${origin}/api/users/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password: PASSWORD }),
    signal: AbortSignal.timeout(10_000),
  });
  assert(res.ok, `로그인 → ${res.status}`);
  const setCookies = res.headers.getSetCookie();
  const user = { username, origin, setCookies, cookie: setCookies.map((c) => c.split(';')[0]).join('; ') };
  users.push(user);
  return user;
}

async function createPost(origin, user) {
  const form = new FormData();
  form.set('content', '배포 확인');
  form.set('image', new Blob([PNG], { type: 'image/png' }), 'verify.png');
  return request(`${origin}/api/posts`, { user, method: 'POST', body: form });
}

async function like(origin, user, postId) {
  const { liked } = await request(`${origin}/api/posts/${postId}/like`, { user, method: 'PUT' });
  assert(liked === true, '좋아요가 눌리지 않음');
}

async function hasLikeNotification(origin, receiver, sender, postId) {
  const { notifications } = await request(`${origin}/api/notifications`, { user: receiver });
  return notifications.some((n) => n.type === 'POST_LIKE' && n.postId === postId && n.actorUsername === sender.username);
}

const sockets = [];

async function openSocket(origin, user) {
  // 브라우저는 Origin(서비스 주소)을 항상 보낸다. 빼면 본 앱의 출처 검사를 건너뛰어, 브라우저에서만 끊기는 문제를 놓친다
  const socket = new WebSocket(`${origin.replace(/^http/, 'ws')}/ws`, { headers: { Cookie: user.cookie, Origin: GATEWAY_URL } });
  sockets.push(socket);
  const messages = [];
  socket.addEventListener('message', (e) => messages.push(JSON.parse(e.data)));
  await new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('WebSocket 연결 시간 초과')), 10_000);
    socket.addEventListener('open', () => { clearTimeout(timer); resolve(); });
    socket.addEventListener('error', () => { clearTimeout(timer); reject(new Error('WebSocket 연결 실패')); });
  });
  return messages;
}

async function likeAcrossPods(receiverOrigin, senderOrigin, receiver, sender) {
  const messages = await openSocket(receiverOrigin, receiver);
  const { id: postId } = await createPost(receiverOrigin, receiver);
  await like(senderOrigin, sender, postId);
  await poll('배지 푸시', 20_000, () => messages.some((m) => m.type === 'noti-badge' && m.count >= 1));
  await poll('알림 목록의 좋아요', 10_000, () => hasLikeNotification(receiverOrigin, receiver, sender, postId));
}

// DM 앱은 회원 이벤트로 만든 사본이 있어야 받아 주므로 가입 직후에는 503일 수 있다
const waitForDmMember = (user, timeoutMs = 30_000) =>
  poll(`${user.username}의 DM 회원 사본`, timeoutMs, () => request(`${GATEWAY_URL}/api/chats`, { user }));

// 로그인 응답에는 회원 id가 없어 액세스 토큰에서 읽는다
function userIdOf(user) {
  const token = user.cookie.match(/JWT_TOKEN=([^;]+)/)[1];
  return JSON.parse(Buffer.from(token.split('.')[1], 'base64url')).userId;
}

async function checkDirectMessage(receiver, sender) {
  await Promise.all([receiver, sender].map((user) => waitForDmMember(user)));
  const messages = await openSocket(GATEWAY_URL, receiver);
  const { roomId } = await request(`${GATEWAY_URL}/api/chats/with/${userIdOf(receiver)}`, { user: sender, method: 'POST' });
  const content = '배포 확인';
  await request(`${GATEWAY_URL}/api/chats/${roomId}/messages`, {
    user: sender, method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ content }),
  });
  await poll('DM 푸시와 배지 신호', 20_000, () => messages.some((m) => m.type === 'chat-badge')
    && messages.some((m) => m.type === 'chat-message' && m.message.roomId === roomId && m.message.content === content));
  const { count } = await request(`${GATEWAY_URL}/api/chats/unread-count`, { user: receiver });
  assert(count === 1, `안 읽은 수 ${count} (기대 1)`);
}

// fetch는 Host 헤더를 바꾸지 못하고 Cookie 헤더를 한 줄로 합쳐서 node:http를 쓴다.
// Cookie를 나눠 보내는 것은 nginx가 헤더 한 줄을 8KB까지만 받아서다.
// DNS 조회에 기대지 않고 서비스 주소에 접속해 Host 헤더(https면 SNI도)를 바꿔 보낸다
function send(path, { base = SERVICE, host = SERVICE.host, cookies = [] } = {}) {
  const headers = ['Host', host, ...cookies.flatMap((cookie) => ['Cookie', cookie])];
  const client = base.protocol === 'https:' ? https : http;
  const options = { headers, servername: host.split(':')[0], signal: AbortSignal.timeout(10_000) };
  return new Promise((resolve, reject) => {
    client.get(`${base.origin}${path}`, options, (res) => {
      res.resume();
      resolve({ status: res.statusCode, headers: res.headers });
    }).on('error', reject);
  });
}

const statusOf = async (path, options) => (await send(path, options)).status;

// 앱이 받은 쿠키를 돌려주는 API가 없어 Tomcat의 요청 헤더 한도(기본 8KB)로 본다.
// 5KB짜리 쿠키 두 개를 더 보내면 다 받는 본 앱은 400이고, 액세스 쿠키만 받는 DM 앱은 200이다
async function checkAccessCookieOnly(user) {
  const cookies = [user.cookie, ...['a', 'b'].map((name) => `${name}=${'x'.repeat(5_000)}`)];
  const [dm, main] = await Promise.all([statusOf('/api/chats', { cookies }), statusOf('/', { cookies })]);
  assert(main === 400, `대조 실패: 본 앱 경로 → ${main} (기대 400)`);
  assert(dm === 200, `/api/chats → ${dm} (기대 200)`);
}

async function checkDmUnauthorized(user) {
  const withoutAccess = user.cookie.split('; ').filter((c) => !c.startsWith('JWT_TOKEN=')).join('; ');
  assert(withoutAccess, '리프레시 쿠키가 없음');
  await request(`${GATEWAY_URL}/api/chats`, { expect: 401 });
  await request(`${GATEWAY_URL}/api/chats`, { user: { cookie: withoutAccess }, expect: 401 });
}

async function checkPhotoHost(user) {
  const { imageUrl } = await createPost(GATEWAY_URL, user);
  const photo = new URL(imageUrl);
  assert(photo.origin === PHOTO.origin, `사진 주소 ${imageUrl} (기대 ${PHOTO.origin})`);
  const expected = [
    [PHOTO.host, photo.pathname, 200],
    [SERVICE.host, photo.pathname, 404],
    [PHOTO.host, '/', 404],
    [PHOTO.host, '/api/posts', 404],
    [PHOTO.host, '/api/chats', 404],
  ];
  for (const [host, path, status] of expected) {
    const actual = await statusOf(path, { host, cookies: [user.cookie] });
    assert(actual === status, `${host}${path} → ${actual} (기대 ${status})`);
  }
}

async function checkRedirect() {
  const plain = new URL(`http://${SERVICE.hostname}`);
  for (const { hostname } of [SERVICE, PHOTO]) {
    const path = '/verify/redirect?q=1&next=%2Fa';
    const { status, headers } = await send(path, { base: plain, host: hostname });
    assert(status === 301, `http://${hostname} → ${status} (기대 301)`);
    assert(headers.location === `https://${hostname}${path}`, `Location ${headers.location}`);
    assert(!headers['strict-transport-security'], `http://${hostname} 응답에 HSTS가 있음`);
  }
}

async function checkHsts(user) {
  const { imageUrl } = await createPost(GATEWAY_URL, user);
  const expected = [
    [SERVICE.host, '/', 200],
    [SERVICE.host, '/api/chats', 401],
    [PHOTO.host, new URL(imageUrl).pathname, 200],
    [PHOTO.host, '/', 404],
    [SERVICE.host, '/uploads/verify.png', 404],
  ];
  for (const [host, path, status] of expected) {
    const res = await send(path, { host });
    assert(res.status === status, `${host}${path} → ${res.status} (기대 ${status})`);
    assert(res.headers['strict-transport-security']?.startsWith('max-age='), `${host}${path}에 HSTS가 없음`);
  }
}

function checkSecureCookies(user) {
  assert(user.setCookies.length > 0, '로그인 쿠키가 없음');
  const insecure = user.setCookies.filter((c) => !/;\s*Secure(;|$)/i.test(c));
  assert(insecure.length === 0, `Secure가 없는 쿠키: ${insecure.map((c) => c.split('=')[0]).join(', ')}`);
}

// 접속 로그의 형식은 NginxProxy(k8s/base/gateway.yaml)의 것이고 세 번째 값이 $remote_addr다
async function checkClientIp(expected) {
  const path = `/verify-ip-${Math.random().toString(36).slice(2, 10)}`;
  await send(path);
  const line = await poll('Gateway 접속 로그', 20_000, async () =>
    (await kubectl('logs', '-l', 'gateway.networking.k8s.io/gateway-name=sns', '--since=2m', '--tail=-1'))
      .split('\n').find((l) => l.includes(`"${path}"`)));
  const actual = line.split(' ')[2];
  assert(actual === expected, `접속 로그의 IP ${actual} (기대 ${expected})`);
}

const probePod = `np-probe-${Math.random().toString(36).slice(2, 8)}`;

async function canConnect(host, port) {
  try {
    await kubectl('exec', probePod, '--', 'nc', '-z', '-w', '2', host, String(port));
    return true;
  } catch (e) {
    // kubectl exec 자체의 실패를 "접속 차단"으로 세지 않는다
    if (/error from server|unable to upgrade|not found/i.test(e.stderr)) throw new Error(e.stderr.trim());
    return false;
  }
}

async function checkNetworkPolicy() {
  await kubectl('run', probePod, '--image=busybox:1.37', '--restart=Never', '--command', '--', 'sleep', '300');
  await kubectl('wait', `pod/${probePod}`, '--for=condition=Ready', '--timeout=60s');
  // 대조: 여기가 안 닿으면 아래가 안 닿는 것은 NetworkPolicy 때문이라고 볼 수 없다
  // sns-nginx는 NGF가 "Gateway이름-GatewayClass이름"으로 만드는 nginx의 Service
  assert(await canConnect('sns-nginx', 80), '대조 실패: 임시 파드에서 Gateway의 nginx Service(sns-nginx:80)에 접속 안 됨');

  // Service에 없는 포트(8089, 8121, 8131)는 NetworkPolicy가 없어도 Service 이름으로는 막히므로 파드 IP로도 본다
  const blocked = [['sns-app', 8080, 8089], ['notification-app', 8120, 8121], ['dm-app', 8130, 8131]];
  const targets = (await Promise.all(blocked.map(async ([app, ...ports]) => {
    const [pod] = await readyPods(app);
    assert(pod, `Ready인 ${app} 파드 없음`);
    return [app, pod.status.podIP].flatMap((host) => ports.map((port) => [host, port]));
  }))).flat();
  const results = await Promise.all(targets.map(([host, port]) => canConnect(host, port)));
  const open = targets.filter((_, i) => results[i]).map((t) => t.join(':'));
  assert(open.length === 0, `임시 파드에서 접속됨: ${open.join(', ')}`);
  return 'Gateway의 nginx Service에는 접속됨';
}

const mainPage = async () => {
  const from = Date.now();
  await request(`${GATEWAY_URL}/`);
  return `${Date.now() - from}ms`;
};

const scale = (app, replicas) => kubectl('scale', `deployment/${app}`, `--replicas=${replicas}`);

async function stopApp(app) {
  await scale(app, 0);
  await poll(`${app} 파드 종료`, 60_000, async () => (await pods(app)).length === 0);
}

const secondsSince = (from) => `${((Date.now() - from) / 1000).toFixed(1)}초`;

async function checkNotificationDown(a, b, receiver, sender) {
  const { id: postId } = await createPost(a, receiver);
  const down = await check('알림 앱 0개: 메인 페이지 200, 좋아요 성공, 알림 API 503', async () => {
    await stopApp('notification-app');
    const took = await mainPage();
    await like(b, sender, postId);
    await request(`${a}/api/notifications`, { user: receiver, expect: 503 });
    await request(`${b}/api/notifications/unread-count`, { user: receiver, expect: 503 });
    return `메인 페이지 ${took}`;
  });
  await check('알림 앱 1개로 복구: 꺼져 있던 동안의 좋아요 알림 반영', async () => {
    assert(down, '앞 확인이 실패해 볼 수 없음');
    await scale('notification-app', 1);
    const from = Date.now();
    await poll('밀린 좋아요 알림', 90_000, () => hasLikeNotification(a, receiver, sender, postId));
    return `복구까지 ${secondsSince(from)}`;
  });
}

async function checkDmDown(user) {
  let newcomer;
  await check('DM 앱 0개: 메인 페이지 200, DM API 502나 503, 새 사용자 가입', async () => {
    await stopApp('dm-app');
    const took = await mainPage();
    // Gateway가 없어진 파드를 빼기까지 잠깐 걸린다
    await poll('DM API 502나 503', 30_000, () => request(`${GATEWAY_URL}/api/chats`, { user, expect: [502, 503] }));
    newcomer = await createUser(GATEWAY_URL, 've');
    return `메인 페이지 ${took}`;
  });
  await check('DM 앱 1개로 복구: 꺼져 있던 동안 가입한 사용자가 DM 사용', async () => {
    assert(newcomer, '앞 확인이 실패해 볼 수 없음');
    await scale('dm-app', 1);
    const from = Date.now();
    await waitForDmMember(newcomer, 90_000);
    return `복구까지 ${secondsSince(from)}`;
  });
}

async function main() {
  // 로컬에서 띄운 앱과 클러스터의 앱이 같은 Kafka 토픽과 컨슈머 그룹을 써서, 한쪽 DB의 이벤트를 다른 쪽이 가져가 버린다
  const localPorts = [];
  // 서버의 클러스터는 Kafka가 따로라 상관없다
  for (const port of options.context === 'sns' ? [8080, 8081, 8083, 8111, 8120, 8121, 8130, 8131] : []) {
    if (await listening('127.0.0.1', port) || await listening('::1', port)) localPorts.push(port);
  }
  if (localPorts.length) {
    console.log(`중단: 맥에서 ${localPorts.join(', ')} 포트가 리슨 중. 로컬에서 띄운 앱을 끄고 다시 실행한다`);
    process.exitCode = 1;
    return;
  }

  try {
    let hosts;
    await check('본 앱 Ready 파드 2개', async () => {
      const ready = await readyPods('sns-app');
      assert(ready.length === 2, `Ready 파드 ${ready.length}개`);
      hosts = await Promise.all(ready.map((pod) => portForward(pod.metadata.name)));
    });

    await check('DM 앱 Ready 파드 1개', async () => {
      const ready = await readyPods('dm-app');
      assert(ready.length === 1, `Ready 파드 ${ready.length}개`);
    });

    let dmReceiver;
    let dmSender;
    const dmChecks = async () => {
      const ready = await check('DM 확인용 사용자 2명 가입, 로그인 (Gateway)', async () => {
        [dmReceiver, dmSender] = await Promise.all([createUser(GATEWAY_URL, 'vc'), createUser(GATEWAY_URL, 'vd')]);
      });
      if (!ready) return;
      await check('DM 전송 → 받는 사람 소켓에 메시지와 배지 신호, 안 읽은 수 1 (모두 Gateway 경유)',
        () => checkDirectMessage(dmReceiver, dmSender));
      await check('Gateway: 사진은 사진 호스트에서만 열리고, 사진 호스트에서는 페이지와 API가 404',
        () => checkPhotoHost(dmSender));
      await check('Gateway: DM 앱에는 액세스 쿠키만 전달', () => checkAccessCookieOnly(dmSender));
      await check('DM API: 토큰이 없거나 리프레시 쿠키만 있으면 401', () => checkDmUnauthorized(dmSender));
      if (HTTPS) {
        await check('HSTS: 본 앱, DM API, 사진 호스트의 응답과 404에 모두 있음', () => checkHsts(dmSender));
        await check('로그인 쿠키에 Secure', () => checkSecureCookies(dmSender));
      }
    };

    let receiver;
    let sender;
    const likeChecks = async () => {
      const ready = await check('확인용 사용자 2명 가입, 로그인', async () => {
        assert(hosts, '본 앱 파드에 붙지 못해 볼 수 없음');
        [receiver, sender] = await Promise.all([createUser(hosts[0], 'va'), createUser(hosts[1], 'vb')]);
      });
      if (!ready) return;
      const [a, b] = hosts;
      await Promise.all([
        check('좋아요 → 알림 저장 → 배지 푸시 (소켓 파드 A, 좋아요 파드 B)', () => likeAcrossPods(a, b, receiver, sender)),
        check('좋아요 → 알림 저장 → 배지 푸시 (소켓 파드 B, 좋아요 파드 A)', () => likeAcrossPods(b, a, sender, receiver)),
      ]);
    };

    await Promise.all([
      likeChecks(),
      dmChecks(),
      check('Gateway 메인 페이지 200', mainPage),
      ...(HTTPS ? [check('http는 같은 경로와 쿼리의 https로 301, HSTS 없음', checkRedirect)] : []),
      ...(options['client-ip']
        ? [check(`Gateway 접속 로그의 클라이언트 IP ${options['client-ip']}`, () => checkClientIp(options['client-ip']))] : []),
      check('NetworkPolicy: 임시 파드에서 본 앱(8080, 8089), 알림 앱(8120, 8121), DM 앱(8130, 8131) 접속 차단', checkNetworkPolicy),
    ]);

    if (options['no-stop']) {
      console.log('건너뜀  알림 앱, DM 앱을 0개로 줄이는 확인(--no-stop)');
    } else {
      if (sender) {
        await checkNotificationDown(...hosts, receiver, sender);
      } else {
        await check('알림 앱 0개 확인', () => assert(false, '확인용 사용자가 없어 볼 수 없음'));
      }
      if (dmSender) {
        await checkDmDown(dmSender);
      } else {
        await check('DM 앱 0개 확인', () => assert(false, '확인용 사용자가 없어 볼 수 없음'));
      }
    }
  } finally {
    await cleanUp();
  }

  console.log(`${failed ? `${failed}개 실패` : '전부 통과'}, ${((Date.now() - startedAt) / 1000).toFixed(1)}초`);
  process.exitCode = failed ? 1 : 0;
}

async function cleanUp() {
  sockets.forEach((socket) => socket.close());
  const attempt = async (what, run) => {
    try {
      await run();
    } catch (e) {
      failed++;
      console.log(`실패  정리(${what}): ${e.message.trim()}`);
    }
  };
  if (!options['no-stop']) {
    await attempt('알림 앱 1개로 되돌리기', () => scale('notification-app', 1));
    await attempt('DM 앱 1개로 되돌리기', () => scale('dm-app', 1));
  }
  await attempt('임시 파드 삭제',
    () => kubectl('delete', 'pod', probePod, '--ignore-not-found', '--wait=false', '--grace-period=0'));
  // 서로의 글에 좋아요한 두 사용자를 동시에 지우면 DB 데드락이 난다
  for (const user of users) {
    await attempt(`${user.username} 회원탈퇴`,
      () => request(`${user.origin}/api/users/me`, { user, method: 'DELETE' }));
  }
  forwards.forEach((child) => child.kill());
}

await main();
