'use strict';

const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

// 운영 파일은 브라우저 스크립트라 window를 넣은 컨텍스트에서 실행해 읽는다
const context = { window: {} };
vm.runInNewContext(
  fs.readFileSync(path.join(__dirname, '../../main/resources/static/js/chatDays.js'), 'utf8'),
  context);
const { dayStarts, dayLabel, compareSent } = context.window.chatDays;

// vm 안에서 만든 배열은 프로토타입이 달라 복사해서 비교한다
const starts = (createdAts) => Array.from(dayStarts(createdAts));

test('날짜가 바뀌는 자리에 한 번만 넣는다', () => {
  assert.deepStrictEqual(starts([
    '2026-11-17T21:15:00', '2026-11-17T21:16:00', '2026-11-18T19:35:00', '2026-11-18T19:36:00'
  ]), [0, 2]);
});

test('같은 날이면 첫 메시지 앞에만 넣는다', () => {
  assert.deepStrictEqual(starts(['2026-11-18T09:00:00', '2026-11-18T23:00:00']), [0]);
});

test('메시지가 없으면 넣지 않는다', () => {
  assert.deepStrictEqual(starts([]), []);
});

test('이전 페이지를 붙였을 때 경계가 같은 날이면 중복되지 않는다', () => {
  const latest = ['2026-11-18T10:00:00', '2026-11-18T11:00:00'];
  const older = ['2026-11-17T10:00:00', '2026-11-18T09:00:00'];
  assert.deepStrictEqual(starts(older.concat(latest)), [0, 1]);
});

test('이전 페이지를 붙였을 때 경계가 다른 날이면 빠지지 않는다', () => {
  const latest = ['2026-11-18T10:00:00'];
  const older = ['2026-11-17T10:00:00', '2026-11-17T11:00:00'];
  assert.deepStrictEqual(starts(older.concat(latest)), [0, 2]);
});

test('자정을 넘긴 메시지 앞에 넣는다', () => {
  assert.deepStrictEqual(starts(['2026-11-18T23:59:59.999999', '2026-11-19T00:00']), [0, 1]);
});

test('초가 없는 createdAt도 같은 날짜로 본다', () => {
  assert.deepStrictEqual(starts(['2026-11-16T12:02', '2026-11-16T12:02:30.5']), [0]);
});

test('뒤바뀌어 도착한 메시지는 createdAt 순서로 정렬된다', () => {
  const arrived = [
    { createdAt: '2026-11-18T23:59:00', id: 1 },
    { createdAt: '2026-11-19T00:00:01', id: 3 },
    { createdAt: '2026-11-18T23:59:59', id: 2 }
  ];
  assert.deepStrictEqual(arrived.sort(compareSent).map(m => m.id), [1, 2, 3]);
});

test('초나 소수 자리가 생략된 createdAt의 순서를 맞게 비교한다', () => {
  assert.ok(compareSent({ createdAt: '2026-11-16T12:02', id: 9 }, { createdAt: '2026-11-16T12:02:00.000001', id: 1 }) < 0);
  assert.ok(compareSent({ createdAt: '2026-11-16T12:02:00.100', id: 9 }, { createdAt: '2026-11-16T12:02:00.100200', id: 1 }) < 0);
});

test('createdAt이 같으면 id 순서다', () => {
  const at = '2026-11-18T10:00:00';
  assert.ok(compareSent({ createdAt: at, id: 2 }, { createdAt: at, id: 10 }) < 0);
  assert.ok(compareSent({ createdAt: at, id: 10 }, { createdAt: at, id: 2 }) > 0);
});

test('올해 날짜 라벨에는 연도를 붙이지 않는다', () => {
  assert.strictEqual(dayLabel('2026-11-18T10:00', new Date(2026, 11, 22)), '11월 18일 수요일');
});

test('다른 해 날짜 라벨에는 연도를 붙인다', () => {
  assert.strictEqual(dayLabel('2025-11-18T10:00:00', new Date(2026, 11, 22)), '2025년 11월 18일 화요일');
});
