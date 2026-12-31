'use strict';

const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const source = fs.readFileSync(path.join(__dirname, '../../main/resources/static/js/notify.js'), 'utf8');

// body가 아직 없는 상태로 실어, 띄우려는 토스트는 DOMContentLoaded에 걸리고 그때 showToast를 갈아 끼워 잡는다
function open(href) {
  const replaced = [];
  const ready = [];
  const toasts = [];
  const context = {
    window: {},
    URL,
    location: { href },
    history: { state: { from: 'feed' }, replaceState: (state, title, url) => replaced.push({ state, url }) },
    sessionStorage: { getItem: () => null },
    document: { body: null, addEventListener: (type, listener) => ready.push(listener) }
  };
  vm.runInNewContext(source, context);
  context.window.showToast = (message, type) => toasts.push({ message, type });
  ready.forEach((listener) => listener());
  return { replaced, toasts };
}

test('notice=not-found면 오류 토스트를 띄우고 주소에서 notice만 지운다', () => {
  const { replaced, toasts } = open('http://localhost:8000/?tab=following&notice=not-found#top');

  assert.deepStrictEqual(toasts, [{ message: '페이지를 찾을 수 없습니다.', type: 'error' }]);
  assert.deepStrictEqual(replaced, [{ state: { from: 'feed' }, url: '/?tab=following#top' }]);
});

test('모르는 값은 토스트 없이 주소에서만 지운다', () => {
  for (const value of ['hello', 'toString', '__proto__', '']) {
    const { replaced, toasts } = open('http://localhost:8000/?notice=' + value);

    assert.deepStrictEqual(toasts, [], value);
    assert.deepStrictEqual(replaced.map((r) => r.url), ['/'], value);
  }
});

test('notice가 없으면 주소를 건드리지 않는다', () => {
  const { replaced, toasts } = open('http://localhost:8000/?tab=following');

  assert.deepStrictEqual(toasts, []);
  assert.deepStrictEqual(replaced, []);
});
