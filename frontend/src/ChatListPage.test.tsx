import { act, screen, waitFor } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { loggedIn, renderApp } from './testApp';

const ROOMS = 'GET /api/chats';
const COUNT = 'GET /api/chats/unread-count';

const room = (over: object) => ({
  roomId: 3, partnerId: 9, partnerUsername: 'friend', partnerProfileImageUrl: null, lastMessage: '안녕',
  lastMessageDeleted: false, lastMessageAt: new Date().toISOString(), unreadCount: 0, ...over,
});
const rooms = (...list: object[]) => ({ body: { rooms: list } });
const items = () => [...document.querySelectorAll('.chat-room-item')];
const text = (item: Element, selector: string) => item.querySelector(selector)?.textContent;

/** 대화방으로 들어갔다 나올 때 필요한 응답 */
const emptyRoom = {
  'GET /api/chats/3': [{ body: { partnerId: 9, partnerUsername: 'friend', partnerProfileImageUrl: null,
    maxMessageLength: 1000 } }],
  'GET /api/chats/3/messages': [{ body: { messages: [], hasNext: false } }],
  'POST /api/chats/3/read': [{ body: { success: true } }],
};

function open(replies: Parameters<typeof renderApp>[1], path = '/chat') {
  return renderApp(path, { ...loggedIn(), ...replies });
}

describe('DM 목록', () => {
  it('불러오는 중을 보인 뒤 방마다 상대, 미리보기, 시각, 안 읽은 수를 보인다', async () => {
    open({
      [ROOMS]: [rooms(
        room({ unreadCount: 100 }),
        room({ roomId: 4, partnerProfileImageUrl: '/p.png', lastMessage: '<b>굵게</b>', unreadCount: 2 }),
        room({ roomId: 5, lastMessage: null, lastMessageDeleted: true }),
        room({ roomId: 6, lastMessage: null }),
      )],
    });
    expect(await screen.findByText('불러오는 중…')).toBeTruthy();
    await waitFor(() => expect(items()).toHaveLength(4));

    const [first, second, third, fourth] = items();
    expect(screen.getByRole('heading', { name: '메시지' })).toBeTruthy();
    expect(first.getAttribute('href')).toBe('/chat/3');
    expect(first.querySelector('.chat-avatar')!.getAttribute('src')).toBe('/images/default-profile.svg');
    expect(text(first, '.chat-room-name')).toBe('friend');
    expect(text(first, '.chat-room-time')).toBe('방금 전');
    expect(text(first, '.chat-room-unread')).toBe('99+');
    expect(first.querySelector('.chat-room-preview')!.classList.contains('unread')).toBe(true);
    expect(second.querySelector('.chat-avatar')!.getAttribute('src')).toBe('/p.png');
    expect(text(second, '.chat-room-preview')).toBe('<b>굵게</b>');
    expect(text(second, '.chat-room-unread')).toBe('2');
    expect(text(third, '.chat-room-preview')).toBe('삭제된 메시지입니다.');
    expect(third.querySelector('.chat-room-unread')).toBeNull();
    expect(third.querySelector('.chat-room-preview')!.classList.contains('unread')).toBe(false);
    expect(text(fourth, '.chat-room-preview')).toBe('대화를 시작해보세요');
  });

  it('방이 없으면 안내한다', async () => {
    open({ [ROOMS]: [rooms()] });

    expect(await screen.findByText(/아직 대화가 없습니다\./)).toBeTruthy();
  });

  it.each([{ status: 500, body: {} }, new TypeError('연결 실패')])('못 받으면 안내하고 헤더는 남는다', async (reply) => {
    open({ [ROOMS]: [reply] });

    expect(await screen.findByText('목록을 불러오지 못했습니다.')).toBeTruthy();
    expect(screen.getByRole('link', { name: 'viewer' })).toBeTruthy();
  });

  it('새 메시지 푸시가 오거나 소켓이 다시 연결되면 다시 받는다', async () => {
    const { sockets, sent } = open({
      [ROOMS]: [rooms(room({})), rooms(room({ lastMessage: '새 글' })), rooms(room({ lastMessage: '재연결' }))],
    });
    await screen.findByText('안녕');

    act(() => {
      sockets[0].open();
      sockets[0].receive({ type: 'chat-message', message: {} });
    });
    expect(await screen.findByText('새 글')).toBeTruthy();

    act(() => sockets[0].close());
    await waitFor(() => expect(sockets).toHaveLength(2), { timeout: 4000 });
    act(() => sockets[1].open());

    expect(await screen.findByText('재연결')).toBeTruthy();
    expect(sent(ROOMS)).toHaveLength(3);
  });

  it('처음 받는 중에 푸시가 오면 한 번 더 받는다', async () => {
    const { sockets, sent } = open({ [ROOMS]: [new Promise<never>(() => {}), rooms(room({}))] });
    await waitFor(() => expect(sent(ROOMS)).toHaveLength(1));

    act(() => sockets[0].receive({ type: 'chat-message', message: {} }));

    expect(await screen.findByText('안녕')).toBeTruthy();
  });

  it('대화방에 다녀오면 옛 목록 없이 불러오는 중부터 새로 받고, 소켓은 하나로 유지한다', async () => {
    const { user, sockets } = open({
      [ROOMS]: [rooms(room({ unreadCount: 2 })), new Promise<never>(() => {})],
      ...emptyRoom,
    });
    await user.click(await screen.findByRole('link', { name: /friend/ }));
    await user.click(await screen.findByRole('link', { name: '목록으로' }));

    expect(screen.getByText('불러오는 중…')).toBeTruthy();
    expect(items()).toHaveLength(0);

    await user.click(screen.getByRole('link', { name: '메시지' }));
    expect(sockets).toHaveLength(1);
    expect(sockets[0].closed).toBe(false);
  });

  it('헤더의 메시지 아이콘은 대화방에서 목록으로 옮긴다', async () => {
    const { user, sockets, sent } = open({ [ROOMS]: [rooms(room({}))], ...emptyRoom }, '/chat/3');
    await waitFor(() => expect(sent('GET /api/chats/3')).toHaveLength(1));

    await user.click(await screen.findByRole('link', { name: '메시지' }));

    await waitFor(() => expect(items()).toHaveLength(1));
    expect(sockets).toHaveLength(1);
  });
});

describe('DM 주소', () => {
  it.each(['/chat', '/chat/3'])('비로그인으로 %s를 열면 로그인 화면으로 보낸다', async (path) => {
    const { location, sockets, sent } = renderApp(path, {});

    await waitFor(() => expect(location.replace).toHaveBeenCalledWith('/login'));
    expect(document.querySelector('.chat-container')).toBeNull();
    expect(sockets).toHaveLength(0);
    expect(sent(COUNT)).toHaveLength(0);
  });

  it('방 번호가 숫자가 아니면 방을 조회하지 않고 목록으로 보낸다', async () => {
    // 준비하지 않은 요청은 실패하므로, 목록이 보이면 방은 조회하지 않고 옮긴 것이다
    const { sent } = open({ [ROOMS]: [rooms(room({}))] }, '/chat/abc');

    await waitFor(() => expect(items()).toHaveLength(1));
    expect(sent('GET /api/chats/abc')).toHaveLength(0);
  });

  it('맞는 화면이 없으면 안내를 남기고 홈을 연다', async () => {
    const { location } = open({}, '/chat/1/x');

    await waitFor(() => expect(location.replace).toHaveBeenCalledWith('/?notice=not-found'));
  });
});
