'use strict';

const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const context = { window: {} };
vm.runInNewContext(
  fs.readFileSync(path.join(__dirname, '../../main/resources/static/js/authForm.js'), 'utf8'),
  context);
const { usernameError, passwordStates, splitError } = context.window.authForm;

// vm 안에서 만든 객체와 배열은 프로토타입이 달라 복사해서 비교한다
const plain = (value) => JSON.parse(JSON.stringify(value));

// 실제 가입 규칙은 서버(UserSignUpRequest)가 화면에 넘긴다. 여기서는 판정 방식만 보므로 임의의 값을 쓴다
const RULE = { min: '2', max: '4', regex: '^[a-z]+$', lengthMessage: '길이 오류', patternMessage: '문자 오류' };

test('길이와 문자 규칙을 지키면 오류가 없다', () => {
  assert.strictEqual(usernameError('ab', RULE), null);
  assert.strictEqual(usernameError('abcd', RULE), null);
});

test('길이를 벗어나면 길이 안내, 문자가 틀리면 문자 안내를 준다', () => {
  assert.strictEqual(usernameError('a', RULE), '길이 오류');
  assert.strictEqual(usernameError('abcde', RULE), '길이 오류');
  assert.strictEqual(usernameError('AB', RULE), '문자 오류');
});

test('비밀번호 조건을 하나씩 판정한다', () => {
  assert.deepStrictEqual(plain(passwordStates('a1', ['[a-z]', '[A-Z]', '\\d'])), [true, false, true]);
});

test('화면에 있는 입력란의 field가 오면 그 입력란의 오류다', () => {
  assert.deepStrictEqual(plain(splitError({ field: 'username', message: '중복' }, ['username', 'password'])),
    { field: 'username', message: '중복' });
});

test('field가 없거나 화면에 없는 field면 폼 전체 오류다', () => {
  assert.deepStrictEqual(plain(splitError({ message: '실패' }, ['username'])), { field: null, message: '실패' });
  assert.deepStrictEqual(plain(splitError({ field: 'etc', message: '실패' }, ['username'])),
    { field: null, message: '실패' });
});

test('401과 429 문구는 서버가 준 그대로 폼 전체 오류다', () => {
  for (const message of ['아이디 또는 비밀번호를 잘못 입력하셨습니다.',
    '시도가 많습니다. 10분 뒤에 다시 시도해 주세요.']) {
    assert.deepStrictEqual(plain(splitError({ message }, [])), { field: null, message });
  }
});

test('message가 없으면 field만 보고 지어내지 않는다', () => {
  assert.deepStrictEqual(plain(splitError({}, ['username'])), { field: null, message: null });
});

/** 서버가 거절한 응답을 send에 넘긴다 */
async function sendRejected(body, onRejected) {
  const errorBox = { textContent: '' };
  const button = { disabled: false };
  const form = { querySelector: (selector) => (selector === '.form-error' ? errorBox : button) };
  context.fetch = () => Promise.resolve({ ok: false, json: () => Promise.resolve(body) });
  context.window.authForm.send(form, '/api', {},
    { fields: [], failMessage: '실패', networkMessage: '연결 실패', onSuccess() {}, onRejected });
  await new Promise((resolve) => setImmediate(resolve));
  return { error: errorBox.textContent, disabled: button.disabled };
}

test('화면이 직접 처리한 거절은 오류를 표시하지 않고 버튼은 다시 눌린다', async () => {
  assert.deepStrictEqual(await sendRejected({ message: '유예' }, () => true), { error: '', disabled: false });
});

test('화면이 처리하지 않은 거절은 오류를 표시한다', async () => {
  assert.deepStrictEqual(await sendRejected({ message: '틀림' }, () => false), { error: '틀림', disabled: false });
  assert.deepStrictEqual(await sendRejected({ message: '틀림' }), { error: '틀림', disabled: false });
});
