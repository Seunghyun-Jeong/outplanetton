'use strict';

const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const source = fs.readFileSync(path.join(__dirname, '../../main/resources/static/js/dmFetch.js'), 'utf8');

// 응답이 오는 시점을 테스트가 정할 수 있게, fetch는 부를 때마다 대기 중인 요청을 하나씩 쌓는다
function setup() {
  const requests = [];
  const context = {
    window: {},
    fetch: (url, options) => new Promise((resolve, reject) => requests.push({ url, options, resolve, reject }))
  };
  vm.runInNewContext(source, context);
  return { dmFetch: context.window.dmFetch, coalesceCalls: context.window.coalesceCalls, requests };
}

const response = (status) => ({ status, ok: status >= 200 && status < 300 });
// 앞 응답에 이어지는 요청이 나갈 때까지 기다린다
const settle = () => new Promise(resolve => setImmediate(resolve));
const urls = (requests) => requests.map(r => r.url);

test('401이 아니면 갱신하지 않고 응답을 그대로 준다', async () => {
  for (const status of [200, 403, 404, 503]) {
    const { dmFetch, requests } = setup();
    const done = dmFetch('/api/chats');
    requests[0].resolve(response(status));
    assert.strictEqual((await done).status, status);
    assert.strictEqual(requests.length, 1);
  }
});

test('401이면 본 앱에서 갱신하고 원래 요청을 같은 내용으로 한 번 다시 보낸다', async () => {
  const { dmFetch, requests } = setup();
  const done = dmFetch('/api/chats/1/messages', { method: 'POST', body: '{"content":"안녕"}' });
  requests[0].resolve(response(401));
  await settle();
  assert.strictEqual(requests[1].url, '/api/auth/refresh');
  assert.strictEqual(requests[1].options.method, 'POST');
  requests[1].resolve(response(204));
  await settle();
  requests[2].resolve(response(200));

  assert.strictEqual((await done).status, 200);
  assert.strictEqual(requests.length, 3);
  assert.strictEqual(requests[2].url, '/api/chats/1/messages');
  assert.strictEqual(requests[2].options.method, 'POST');
  assert.strictEqual(requests[2].options.body, '{"content":"안녕"}');
  assert.strictEqual(requests[2].options.credentials, 'include');
});

test('다시 보낸 요청도 401이면 더 시도하지 않고 401을 돌려준다', async () => {
  const { dmFetch, requests } = setup();
  const done = dmFetch('/api/chats');
  requests[0].resolve(response(401));
  await settle();
  requests[1].resolve(response(204));
  await settle();
  requests[2].resolve(response(401));

  assert.strictEqual((await done).status, 401);
  assert.strictEqual(requests.length, 3);
});

test('갱신이 실패하면 다시 보내지 않고 401을 돌려준다', async () => {
  for (const fail of [r => r.resolve(response(401)), r => r.reject(new Error('offline'))]) {
    const { dmFetch, requests } = setup();
    const done = dmFetch('/api/chats');
    requests[0].resolve(response(401));
    await settle();
    fail(requests[1]);

    assert.strictEqual((await done).status, 401);
    assert.strictEqual(requests.length, 2);
  }
});

test('동시에 401을 받은 요청들은 갱신 하나를 같이 기다린다', async () => {
  const { dmFetch, requests } = setup();
  const done = [dmFetch('/api/chats'), dmFetch('/api/chats/unread-count')];
  requests[0].resolve(response(401));
  requests[1].resolve(response(401));
  await settle();
  assert.deepStrictEqual(urls(requests).slice(2), ['/api/auth/refresh']);
  requests[2].resolve(response(204));
  await settle();
  assert.deepStrictEqual(urls(requests).slice(3), ['/api/chats', '/api/chats/unread-count']);
  requests[3].resolve(response(200));
  requests[4].resolve(response(200));
  assert.deepStrictEqual((await Promise.all(done)).map(r => r.status), [200, 200]);
});

test('갱신이 끝난 뒤에 다시 401을 받으면 새로 갱신한다', async () => {
  const { dmFetch, requests } = setup();
  for (let round = 0; round < 2; round++) {
    const first = requests.length;
    const done = dmFetch('/api/chats');
    requests[first].resolve(response(401));
    await settle();
    assert.strictEqual(requests[first + 1].url, '/api/auth/refresh');
    requests[first + 1].resolve(response(204));
    await settle();
    requests[first + 2].resolve(response(200));
    await done;
  }
});

// 조회가 끝나는 시점을 테스트가 정한다
function slowTask() {
  const runs = [];
  return { runs, task: () => new Promise(resolve => runs.push(resolve)) };
}

test('조회 중에 온 신호는 몇 번이든 끝난 뒤 조회 한 번으로 합친다', async () => {
  const { coalesceCalls } = setup();
  const { runs, task } = slowTask();
  const signal = coalesceCalls(task);

  signal();
  signal();
  signal();
  signal();
  assert.strictEqual(runs.length, 1);
  runs[0]();
  await settle();
  assert.strictEqual(runs.length, 2, '마지막 신호 뒤의 조회가 있어야 한다');
  runs[1]();
  await settle();
  assert.strictEqual(runs.length, 2);
});

test('합친 조회 중에 또 신호가 오면 한 번 더 조회하고, 끝난 뒤의 신호는 바로 조회한다', async () => {
  const { coalesceCalls } = setup();
  const { runs, task } = slowTask();
  const signal = coalesceCalls(task);

  signal();
  signal();
  runs[0]();
  await settle();
  signal();
  runs[1]();
  await settle();
  assert.strictEqual(runs.length, 3);
  runs[2]();
  await settle();

  signal();
  assert.strictEqual(runs.length, 4);
});
