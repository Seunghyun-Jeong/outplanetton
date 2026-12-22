// 쿠버네티스에 배포한 두 앱을 확인한다. 실행: node k8s/verify.mjs (k8s/deploy.sh 뒤에)
import { execFile, spawn } from 'node:child_process';
import { connect } from 'node:net';
import { promisify } from 'node:util';

const exec = promisify(execFile);
const KUBE = ['--context', 'sns', '-n', 'sns'];
const NODE_PORT_URL = 'http://127.0.0.1:30080';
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
        resolve(`127.0.0.1:${port}`);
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
  assert(res.status === expect, `${options.method ?? 'GET'} ${new URL(url).pathname} → ${res.status} (기대 ${expect}) ${body.slice(0, 200)}`);
  return res.headers.get('content-type')?.includes('json') ? JSON.parse(body) : res;
}

const users = [];

async function createUser(host, prefix) {
  const username = `${prefix}${Math.random().toString(36).slice(2, 10)}`;
  await request(`http://${host}/api/users/signup`, {
    method: 'POST', body: new URLSearchParams({ username, password: PASSWORD }),
  });
  const res = await fetch(`http://${host}/api/users/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password: PASSWORD }),
    signal: AbortSignal.timeout(10_000),
  });
  assert(res.ok, `로그인 → ${res.status}`);
  const user = { username, host, cookie: res.headers.getSetCookie().map((c) => c.split(';')[0]).join('; ') };
  users.push(user);
  return user;
}

async function createPost(host, user) {
  const form = new FormData();
  form.set('content', '배포 확인');
  form.set('image', new Blob([PNG], { type: 'image/png' }), 'verify.png');
  return (await request(`http://${host}/api/posts`, { user, method: 'POST', body: form })).id;
}

async function like(host, user, postId) {
  const { liked } = await request(`http://${host}/api/posts/${postId}/like`, { user, method: 'POST' });
  assert(liked === true, '좋아요가 눌리지 않음');
}

async function hasLikeNotification(host, receiver, sender, postId) {
  const { notifications } = await request(`http://${host}/api/notifications`, { user: receiver });
  return notifications.some((n) => n.type === 'POST_LIKE' && n.postId === postId && n.actorUsername === sender.username);
}

const sockets = [];

async function openSocket(host, user) {
  const socket = new WebSocket(`ws://${host}/ws`, { headers: { Cookie: user.cookie } });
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

async function likeAcrossPods(receiverHost, senderHost, receiver, sender) {
  const messages = await openSocket(receiverHost, receiver);
  const postId = await createPost(receiverHost, receiver);
  await like(senderHost, sender, postId);
  await poll('배지 푸시', 20_000, () => messages.some((m) => m.type === 'noti-badge' && m.count >= 1));
  await poll('알림 목록의 좋아요', 10_000, () => hasLikeNotification(receiverHost, receiver, sender, postId));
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
  const [notificationPod] = await readyPods('notification-app');
  assert(notificationPod, 'Ready인 알림 앱 파드 없음');
  const ip = notificationPod.status.podIP;

  // 대조: 여기가 안 닿으면 아래가 안 닿는 것은 NetworkPolicy 때문이라고 볼 수 없다
  assert(await canConnect('sns-app', 8080), '대조 실패: 임시 파드에서 본 앱 Service(sns-app:8080)에 접속 안 됨');

  const targets = [['notification-app', 8120], ['notification-app', 8121], [ip, 8120], [ip, 8121]];
  const results = await Promise.all(targets.map(([host, port]) => canConnect(host, port)));
  const open = targets.filter((_, i) => results[i]).map((t) => t.join(':'));
  assert(open.length === 0, `본 앱이 아닌 파드에서 접속됨: ${open.join(', ')}`);
  return '본 앱 Service에는 접속됨';
}

const mainPage = async () => {
  const from = Date.now();
  await request(`${NODE_PORT_URL}/`);
  return `${Date.now() - from}ms`;
};

async function checkNotificationDown(a, b, receiver, sender) {
  const postId = await createPost(a, receiver);
  const down = await check('알림 앱 0개: 메인 페이지 200, 좋아요 성공, 알림 API 503', async () => {
    await kubectl('scale', 'deployment/notification-app', '--replicas=0');
    await poll('알림 앱 파드 종료', 60_000, async () => (await pods('notification-app')).length === 0);
    const took = await mainPage();
    await like(b, sender, postId);
    await request(`http://${a}/api/notifications`, { user: receiver, expect: 503 });
    await request(`http://${b}/api/notifications/unread-count`, { user: receiver, expect: 503 });
    return `메인 페이지 ${took}`;
  });
  await check('알림 앱 1개로 복구: 꺼져 있던 동안의 좋아요 알림 반영', async () => {
    assert(down, '앞 확인이 실패해 볼 수 없음');
    await kubectl('scale', 'deployment/notification-app', '--replicas=1');
    const from = Date.now();
    await poll('밀린 좋아요 알림', 90_000, () => hasLikeNotification(a, receiver, sender, postId));
    return `복구까지 ${((Date.now() - from) / 1000).toFixed(1)}초`;
  });
}

async function main() {
  // 로컬에서 띄운 앱과 클러스터의 앱이 같은 Kafka 토픽과 컨슈머 그룹을 써서, 한쪽 DB의 이벤트를 다른 쪽이 가져가 버린다
  const localPorts = [];
  for (const port of [8080, 8081, 8083, 8111, 8120, 8121]) {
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
      check('NodePort 메인 페이지 200', mainPage),
      check('NetworkPolicy: 본 앱이 아닌 파드에서 알림 앱 8120, 8121 접속 차단', checkNetworkPolicy),
    ]);

    if (sender) {
      await checkNotificationDown(...hosts, receiver, sender);
    } else {
      await check('알림 앱 0개 확인', () => assert(false, '확인용 사용자가 없어 볼 수 없음'));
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
  await attempt('알림 앱 1개로 되돌리기', () => kubectl('scale', 'deployment/notification-app', '--replicas=1'));
  await attempt('임시 파드 삭제',
    () => kubectl('delete', 'pod', probePod, '--ignore-not-found', '--wait=false', '--grace-period=0'));
  // 서로의 글에 좋아요한 두 사용자를 동시에 지우면 DB 데드락이 난다
  for (const user of users) {
    await attempt(`${user.username} 회원탈퇴`,
      () => request(`http://${user.host}/api/users/me`, { user, method: 'DELETE' }));
  }
  forwards.forEach((child) => child.kill());
}

await main();
