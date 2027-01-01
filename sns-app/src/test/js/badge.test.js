'use strict';

const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const source = fs.readFileSync(path.join(__dirname, '../../main/resources/static/js/badge.js'), 'utf8');

// 응답이 오는 시점을 테스트가 정할 수 있게, fetch는 부를 때마다 대기 중인 요청을 하나씩 쌓는다
function setup() {
  const requests = [];
  const context = {
    window: {},
    fetch: (url) => new Promise((resolve, reject) => requests.push({ url, resolve, reject }))
  };
  vm.runInNewContext(source, context);
  const el = { textContent: '', style: { display: 'none' } };
  const { createBadge, showBadgeIn } = context.window;
  return { badge: createBadge(showBadgeIn(el), '/count'), el, requests, createBadge };
}

const ok = (count) => ({ ok: true, json: async () => ({ count }) });

async function loaded(count) {
  const s = setup();
  const done = s.badge.load();
  s.requests[0].resolve(ok(count));
  await done;
  return s;
}

test('조회한 수를 보여준다', async () => {
  const { el, requests } = await loaded(3);
  assert.strictEqual(requests[0].url, '/count');
  assert.strictEqual(String(el.textContent), '3');
  assert.strictEqual(el.style.display, 'flex');
});

test('100 이상은 99+로 보여준다', async () => {
  assert.strictEqual(String((await loaded(99)).el.textContent), '99');
  assert.strictEqual((await loaded(100)).el.textContent, '99+');
});

test('0이면 숨긴다', () => {
  const { badge, el } = setup();
  badge.set(2);
  badge.set(0);
  assert.strictEqual(el.style.display, 'none');
});

test('표시 함수에는 라벨만 넘기고, 숨길 때는 빈 문자열이다', () => {
  const labels = [];
  const badge = setup().createBadge((label) => labels.push(label), '/count');
  badge.set(7);
  badge.set(100);
  badge.set(0);
  assert.deepStrictEqual(labels, ['7', '99+', '']);
});

test('응답이 실패하면 숨긴다', async () => {
  const { badge, el, requests } = setup();
  badge.set(2);
  const done = badge.load();
  requests[0].resolve({ ok: false });
  await done;
  assert.strictEqual(el.style.display, 'none');
});

test('네트워크 오류는 조용히 넘기고 보이던 수를 둔다', async () => {
  const { badge, el, requests } = setup();
  badge.set(2);
  const done = badge.load();
  requests[0].reject(new Error('offline'));
  await done;
  assert.strictEqual(String(el.textContent), '2');
  assert.strictEqual(el.style.display, 'flex');
});

test('늦게 온 조회 응답은 그 사이에 들어온 푸시 값을 덮지 않는다', async () => {
  const { badge, el, requests } = setup();
  const done = badge.load();
  badge.set(5);
  requests[0].resolve(ok(1));
  await done;
  assert.strictEqual(String(el.textContent), '5');
});

// 채팅방을 열면 첫 조회가 끝나기 전에 읽음 처리 뒤의 조회가 또 나간다
test('조회가 겹치면 응답 순서와 관계없이 나중에 보낸 조회의 값이 남는다', async () => {
  for (const order of [[0, 1], [1, 0]]) {
    const { badge, el, requests } = setup();
    const done = [badge.load(), badge.load()];
    const responses = [ok(2), ok(0)];
    for (const i of order) {
      requests[i].resolve(responses[i]);
      await done[i];
    }
    assert.strictEqual(el.style.display, 'none', '응답 순서 ' + order);
  }
});
