import { QueryClientProvider } from '@tanstack/react-query';
import { cleanup, render } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router';
import { afterEach, vi } from 'vitest';
import './staticScripts';
import { createQueryClient } from './api';
import { App } from './App';

type Reply = { status?: number; body: unknown } | Error | Promise<never>;

/** "POST /api/users/login" 같은 키마다 응답을 차례로 준다. 마지막 응답은 계속 쓴다 */
export function renderApp(path: string, replies: Record<string, Reply[]>) {
  const requests: { key: string; body: RequestInit['body'] }[] = [];
  const queues: Record<string, Reply[]> = {
    'GET /api/users/me': [{ status: 401, body: { message: '로그인이 필요합니다.' } }],
    ...replies,
  };
  vi.stubGlobal('fetch', async (url: string, init?: RequestInit) => {
    const key = `${init?.method ?? 'GET'} ${url}`;
    const queue = queues[key];
    if (!queue) throw new Error(`준비하지 않은 요청: ${key}`);
    requests.push({ key, body: init?.body });
    const reply = queue.length > 1 ? queue.shift()! : queue[0];
    if (reply instanceof Promise) return reply;
    if (reply instanceof Error) throw reply;
    return new Response(JSON.stringify(reply.body), { status: reply.status ?? 200 });
  });
  const location = { assign: vi.fn(), replace: vi.fn() };
  vi.stubGlobal('location', location);

  render(
    <QueryClientProvider client={createQueryClient()}>
      <MemoryRouter initialEntries={[path]}>
        <App />
      </MemoryRouter>
    </QueryClientProvider>,
  );
  const sent = (key: string) => requests.filter((request) => request.key === key).map((request) => request.body);
  return { user: userEvent.setup(), location, sent };
}

afterEach(() => {
  cleanup();
  // notify.js가 body에 붙인 토스트와 확인창
  document.body.replaceChildren();
  sessionStorage.clear();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});
