'use strict';

const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const source = fs.readFileSync(path.join(__dirname, '../../main/resources/static/js/pushSocket.js'), 'utf8');

// 시각과 타이머를 테스트가 움직인다
function setup() {
  let now = 1000000;
  let nextId = 0;
  const timers = new Map();
  const sockets = [];
  const messages = [];
  let reconnected = 0;

  class FakeSocket {
    static OPEN = 1;
    constructor(url) {
      this.url = url;
      this.readyState = 0;
      this.sent = [];
      this.closed = false;
      sockets.push(this);
    }
    send(data) { this.sent.push(data); }
    close() {
      this.closed = true;
      this.readyState = 3;
      if (this.onclose) this.onclose();
    }
    open() { this.readyState = 1; this.onopen(); }
    receive(data) { this.onmessage({ data }); }
  }

  const schedule = (run, delay, every) => {
    timers.set(++nextId, { run, at: now + delay, every });
    return nextId;
  };
  const context = {
    window: {},
    WebSocket: FakeSocket,
    location: { protocol: 'https:', host: 'example.test' },
    Date: { now: () => now },
    setTimeout: (run, delay) => schedule(run, delay, 0),
    setInterval: (run, delay) => schedule(run, delay, delay),
    clearTimeout: (id) => timers.delete(id),
    clearInterval: (id) => timers.delete(id)
  };
  vm.runInNewContext(source, context);

  function advance(ms) {
    const end = now + ms;
    for (;;) {
      const due = [...timers].filter(([, t]) => t.at <= end).sort((a, b) => a[1].at - b[1].at)[0];
      if (!due) break;
      const [id, timer] = due;
      now = timer.at;
      if (timer.every) timer.at += timer.every;
      else timers.delete(id);
      timer.run();
    }
    now = end;
  }

  const push = context.window.connectPushSocket({
    onMessage: (data) => messages.push(data),
    onReconnect: () => reconnected++
  });
  return { push, sockets, messages, timers, advance, reconnected: () => reconnected };
}

test('페이지와 같은 호스트의 /ws에 연결하고, https면 wss를 쓴다', () => {
  const { sockets, push } = setup();
  assert.strictEqual(sockets[0].url, 'wss://example.test/ws');
  assert.strictEqual(push.isOpen(), false);
  sockets[0].open();
  assert.strictEqual(push.isOpen(), true);
});

test('ping에는 pong으로 답하고 넘기지 않으며, JSON이 아닌 메시지는 무시한다', () => {
  const { sockets, messages } = setup();
  sockets[0].open();
  sockets[0].receive('{"type":"ping"}');
  sockets[0].receive('not json');
  sockets[0].receive('{"type":"chat-badge"}');

  assert.deepStrictEqual(sockets[0].sent, ['{"type":"pong"}']);
  assert.deepStrictEqual(JSON.parse(JSON.stringify(messages)), [{ type: 'chat-badge' }]);
});

test('끊기면 3초 뒤 다시 연결하고, 첫 연결이 아닐 때만 onReconnect를 부른다', () => {
  const { sockets, advance, reconnected } = setup();
  sockets[0].open();
  assert.strictEqual(reconnected(), 0);

  sockets[0].close();
  advance(2999);
  assert.strictEqual(sockets.length, 1);
  advance(1);
  assert.strictEqual(sockets.length, 2);
  sockets[1].open();
  assert.strictEqual(reconnected(), 1);
});

test('서버가 100초 넘게 조용하면 닫는다', () => {
  const { sockets, advance } = setup();
  sockets[0].open();
  advance(60000);
  sockets[0].receive('{"type":"ping"}');
  advance(90000);
  assert.strictEqual(sockets[0].closed, false);
  advance(30000);
  assert.strictEqual(sockets[0].closed, true);
});

test('close 뒤에는 다시 연결하지 않고 타이머를 남기지 않는다', () => {
  for (const before of [(s) => s.sockets[0].open(), (s) => s.sockets[0].close(), () => {}]) {
    const s = setup();
    before(s);
    s.push.close();

    assert.strictEqual(s.sockets[0].closed, true);
    assert.strictEqual(s.timers.size, 0);
    s.advance(10000);
    assert.strictEqual(s.sockets.length, 1);
  }
});
