import { QueryClientProvider } from '@tanstack/react-query';
import { cleanup, render } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router';
import { afterEach, vi } from 'vitest';
import './testBrowser';
import './staticScripts';
import { createQueryClient } from './api';
import { App } from './App';

type Answer = { status?: number; body: unknown };
type Reply = Answer | Error | Promise<Answer>;

/** jsdom의 WebSocket은 실제로 연결을 시도해서 가짜로 바꾼다. 서버 쪽 동작은 테스트가 부른다 */
export class FakeSocket {
  static OPEN = 1;
  static opened: FakeSocket[] = [];
  readyState = 0;
  closed = false;
  onopen?: () => void;
  onmessage?: (event: { data: string }) => void;
  onclose?: () => void;

  constructor(readonly url: string) {
    FakeSocket.opened.push(this);
  }

  send() {}

  close() {
    this.closed = true;
    this.readyState = 3;
    this.onclose?.();
  }

  open() {
    this.readyState = FakeSocket.OPEN;
    this.onopen?.();
  }

  receive(data: unknown) {
    this.onmessage?.({ data: JSON.stringify(data) });
  }
}

/** 로그인한 회원의 내 정보 응답 */
export const loggedIn = (role = 'USER') => ({
  'GET /api/users/me': [{ body: { id: 7, username: 'viewer', role, withdrawalGraceDays: 30 } }],
});

/** 테스트가 원하는 때에 보내는 응답 */
export function deferred() {
  let reply!: (answer: Answer) => void;
  const promise = new Promise<Answer>((resolve) => {
    reply = resolve;
  });
  return { promise, reply };
}

/** "POST /api/users/login" 같은 키마다 응답을 차례로 준다. 마지막 응답은 계속 쓴다 */
export function renderApp(path: string, replies: Record<string, Reply[]>) {
  const requests: { key: string; body: RequestInit['body'] }[] = [];
  const queues: Record<string, Reply[]> = {
    'GET /api/users/me': [{ status: 401, body: { message: '로그인이 필요합니다.' } }],
    'GET /api/chats/unread-count': [{ body: { count: 0 } }],
    'GET /api/notifications/unread-count': [{ body: { count: 0 } }],
    ...replies,
  };
  vi.stubGlobal('fetch', async (url: string, init?: RequestInit) => {
    const key = `${init?.method ?? 'GET'} ${url}`;
    const queue = queues[key];
    if (!queue) throw new Error(`준비하지 않은 요청: ${key}`);
    requests.push({ key, body: init?.body });
    const reply = await (queue.length > 1 ? queue.shift()! : queue[0]);
    if (reply instanceof Error) throw reply;
    return new Response(JSON.stringify(reply.body), { status: reply.status ?? 200 });
  });
  const location = { assign: vi.fn(), replace: vi.fn(), href: '', protocol: 'http:', host: 'localhost:8000' };
  vi.stubGlobal('location', location);
  FakeSocket.opened = [];
  vi.stubGlobal('WebSocket', FakeSocket);

  const { unmount } = render(
    <QueryClientProvider client={createQueryClient()}>
      <MemoryRouter initialEntries={[path]}>
        <App />
      </MemoryRouter>
    </QueryClientProvider>,
  );
  const sent = (key: string) => requests.filter((request) => request.key === key).map((request) => request.body);
  return { user: userEvent.setup(), location, sent, sockets: FakeSocket.opened, unmount };
}

afterEach(() => {
  cleanup();
  vi.useRealTimers();
  // notify.js가 body에 붙인 토스트와 확인창
  document.body.replaceChildren();
  sessionStorage.clear();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});
