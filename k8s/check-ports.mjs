// 밖에서 TCP 포트를 모두 접속해 22, 80, 443만 열려 있는지 확인한다. 실행: node k8s/check-ports.mjs <호스트>
// 방화벽 안쪽에서 돌리면 의미가 없어 서버가 아닌 곳에서 돌린다. UDP는 응답이 없는 것만으로 열림을 판별할 수 없어 보지 않는다
import { connect } from 'node:net';
import { lookup } from 'node:dns/promises';

const ALLOWED = [22, 80, 443];
// 필터링된 서버도 1분 안팎에 끝나는 수다. macOS의 임시 포트(16384개)보다 작아야 한다.
// 파일 디스크립터는 Node가 시작할 때 소프트 한도를 하드 한도까지 올려 셸의 기본값(256)에 걸리지 않는다
const CONCURRENCY = 1500;
// 방화벽이 버린 패킷은 응답이 없어 이 시간이 지나면 닫힘으로 본다. SYN이 한 번 유실돼도 재전송(1초 뒤)의
// 응답을 받을 수 있게 1초보다 길게 둔다. 전부 필터링되면 65535 / 1500 x 1.5초 = 약 66초
const TIMEOUT_MS = 1500;
const CLOSED = new Set(['ECONNREFUSED', 'ECONNRESET']);

const host = process.argv[2];
if (!host) {
  console.error('사용법: node k8s/check-ports.mjs <호스트>');
  process.exit(2);
}
// 이름 조회를 포트마다 하지 않고, 조회에 실패하면 "모두 닫힘"이 아니라 오류로 끝낸다
const { address } = await lookup(host);

function probe(port) {
  return new Promise((resolve, reject) => {
    const socket = connect({ host: address, port });
    const done = (result) => {
      clearTimeout(timer);
      socket.destroy();
      resolve(result);
    };
    const timer = setTimeout(() => done('filtered'), TIMEOUT_MS);
    socket.on('connect', () => done('open'));
    socket.on('error', (e) => {
      if (CLOSED.has(e.code)) return done('closed');
      if (e.code === 'ETIMEDOUT') return done('filtered');
      // EMFILE, EADDRNOTAVAIL, ENETUNREACH 같은 이쪽 오류를 닫힘으로 세면 보지 못한 포트가 통과한다
      clearTimeout(timer);
      socket.destroy();
      reject(new Error(`${port}번 포트를 확인하지 못함: ${e.message}`));
    });
  });
}

const startedAt = Date.now();
const open = [];
let next = 1;
try {
  await Promise.all(Array.from({ length: CONCURRENCY }, async () => {
    while (next <= 65535) {
      const port = next++;
      if (await probe(port) === 'open') open.push(port);
    }
  }));
} catch (e) {
  console.log(`실패  ${e.message}`);
  process.exit(1);
}

open.sort((a, b) => a - b);
const extra = open.filter((port) => !ALLOWED.includes(port));
// 셋이 열려 있는지도 본다. 서버가 꺼져 있거나 주소가 틀리면 "열린 포트 없음"으로 통과하기 때문이다
const missing = ALLOWED.filter((port) => !open.includes(port));
console.log(`${host}(${address}) 열린 포트: ${open.join(', ') || '없음'}, ${((Date.now() - startedAt) / 1000).toFixed(1)}초`);
if (extra.length) console.log(`실패  열려 있으면 안 되는 포트: ${extra.join(', ')}`);
if (missing.length) console.log(`실패  열려 있어야 하는데 닫힌 포트: ${missing.join(', ')}`);
if (!extra.length && !missing.length) console.log('통과');
process.exitCode = extra.length || missing.length ? 1 : 0;
