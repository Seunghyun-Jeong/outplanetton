import { act, screen, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { loggedIn, renderApp } from './testApp';

const CHAT_COUNT = 'GET /api/chats/unread-count';
const NOTI_COUNT = 'GET /api/notifications/unread-count';
const LIST = 'GET /api/notifications';
const READ = 'POST /api/notifications/read';
const count = (value: number) => ({ body: { count: value } });
const badge = (id: string) => document.getElementById(id)!;
const shown = (id: string) => (badge(id).style.display === 'none' ? null : badge(id).textContent);

async function open(replies: Parameters<typeof renderApp>[1] = {}, role?: string) {
  const app = renderApp('/password', {
    ...loggedIn(role),
    'GET /api/users/signup-rules': [{ status: 500, body: {} }],
    ...replies,
  });
  await screen.findByRole('link', { name: 'viewer' });
  return app;
}

const openMenu = (user: Awaited<ReturnType<typeof open>>['user']) =>
  user.click(screen.getByRole('button', { name: '메뉴' }));

describe('로그인 헤더', () => {
  it('비로그인이면 배지를 조회하지 않고 소켓을 연결하지 않는다', async () => {
    const { sent, sockets } = renderApp('/login', {});
    await screen.findByRole('heading', { name: '로그인' });

    expect(screen.queryByRole('link', { name: '메시지' })).toBeNull();
    expect(sent(CHAT_COUNT)).toHaveLength(0);
    expect(sent(NOTI_COUNT)).toHaveLength(0);
    expect(sockets).toHaveLength(0);
  });

  it('안 읽은 수를 배지에 보이고 100부터는 99+로 보인다', async () => {
    const { sockets } = await open({ [CHAT_COUNT]: [count(3)], [NOTI_COUNT]: [count(100)] });

    await waitFor(() => expect(shown('chatBadge')).toBe('3'));
    await waitFor(() => expect(shown('notiBadge')).toBe('99+'));
    expect(sockets.map((socket) => socket.url)).toEqual(['ws://localhost:8000/ws']);
  });

  it('0이면 숨기고, 소켓 신호가 오면 DM 수는 다시 조회하고 알림 수는 받은 값으로 바꾼다', async () => {
    const { sockets, sent } = await open({ [CHAT_COUNT]: [count(0), count(2)] });
    await waitFor(() => expect(sent(CHAT_COUNT)).toHaveLength(1));
    expect(shown('chatBadge')).toBeNull();
    expect(shown('notiBadge')).toBeNull();

    act(() => {
      sockets[0].open();
      sockets[0].receive({ type: 'chat-badge' });
      sockets[0].receive({ type: 'noti-badge', count: 5 });
    });

    await waitFor(() => expect(shown('chatBadge')).toBe('2'));
    expect(shown('notiBadge')).toBe('5');
  });

  it('소켓이 다시 연결되면 두 수를 다시 조회한다', async () => {
    const { sockets, sent } = await open({ [CHAT_COUNT]: [count(0), count(1)], [NOTI_COUNT]: [count(0), count(4)] });
    act(() => {
      sockets[0].open();
      sockets[0].close();
    });
    await waitFor(() => expect(sockets).toHaveLength(2), { timeout: 4000 });
    expect(sent(CHAT_COUNT)).toHaveLength(1);

    act(() => sockets[1].open());

    await waitFor(() => expect(shown('chatBadge')).toBe('1'));
    await waitFor(() => expect(shown('notiBadge')).toBe('4'));
  });

  it('헤더가 언마운트되면 소켓을 닫는다', async () => {
    const { sockets, unmount } = await open();

    unmount();

    expect(sockets.every((socket) => socket.closed)).toBe(true);
  });

  it('닉네임과 메뉴의 프로필 링크를 보이고, 비밀번호 변경은 회원탈퇴 위에 있다', async () => {
    const { user } = await open();
    await openMenu(user);

    expect(screen.getByRole('link', { name: 'viewer' }).getAttribute('href')).toBe('/profile/7');
    expect(screen.getByRole('link', { name: '메시지' }).getAttribute('href')).toBe('/chat');
    const menu = document.getElementById('dropdownMenu')!;
    expect([...menu.querySelectorAll('button')].map((item) => item.textContent))
      .toEqual(['내 프로필', '게시글 작성', '로그아웃', '비밀번호 변경', '회원탈퇴']);
    expect([...menu.querySelectorAll('a')].map((item) => item.getAttribute('href')))
      .toEqual(['/profile/7', '/post', '/password']);
  });

  it('ADMIN이면 관리자 메뉴가 있다', async () => {
    const { user } = await open({}, 'ADMIN');
    await openMenu(user);

    expect(screen.getByRole('link', { name: '신고 확인' }).getAttribute('href')).toBe('/admin/reports');
    expect(screen.getByRole('link', { name: '정지 유저 목록' }).getAttribute('href')).toBe('/admin/suspended-users');
  });

  it.each([0, 1])('로그아웃 버튼(%i)을 누르면 로그아웃하고 홈으로 이동한다', async (index) => {
    const { user, location, sent } = await open({ 'POST /api/users/logout': [{ body: {} }] });
    await openMenu(user);

    await user.click(screen.getAllByRole('button', { name: '로그아웃' })[index]);

    await waitFor(() => expect(location.href).toBe('/'));
    expect(sent('POST /api/users/logout')).toHaveLength(1);
  });
});

describe('회원탈퇴', () => {
  const DELETE = 'DELETE /api/users/me';

  async function ask(replies: Parameters<typeof renderApp>[1] = {}) {
    const app = await open(replies);
    await openMenu(app.user);
    await app.user.click(screen.getByRole('button', { name: '회원탈퇴' }));
    expect(screen.getByText(
      '탈퇴하면 프로필과 글이 바로 숨겨지고 30일 뒤 완전히 삭제됩니다. 그전에 다시 로그인하면 취소할 수 있습니다.')).toBeTruthy();
    return app;
  }

  it('확인창에서 취소하면 요청하지 않는다', async () => {
    const { user, sent } = await ask();

    await user.click(screen.getByRole('button', { name: '취소' }));

    expect(sent(DELETE)).toHaveLength(0);
  });

  it('확인하면 요청하고 안내를 남긴 뒤 로그인 화면으로 이동한다', async () => {
    const { user, location, sent } = await ask({ [DELETE]: [{ body: {} }] });

    await user.click(screen.getByRole('button', { name: '탈퇴' }));

    await waitFor(() => expect(location.href).toBe('/login'));
    expect(sent(DELETE)).toHaveLength(1);
    expect(sessionStorage.getItem('pendingToast')).toContain('30일 안에 다시 로그인하면 취소할 수 있습니다.');
  });

  it('실패하면 서버 문구를 토스트로 보인다', async () => {
    const { user, location } = await ask({ [DELETE]: [{ status: 500, body: { message: '탈퇴 실패' } }] });

    await user.click(screen.getByRole('button', { name: '탈퇴' }));

    expect(await screen.findByText('탈퇴 실패')).toBeTruthy();
    expect(location.href).toBe('');
  });
});

describe('알림 목록', () => {
  const row = (over: object) => ({
    id: 1, type: 'FOLLOW', actorId: 3, actorUsername: 'friend', actorProfileImageUrl: null, postId: null,
    postImageUrl: null, commentContent: null, message: '회원님을 팔로우하기 시작했습니다.',
    createdAt: new Date().toISOString(), read: false, ...over,
  });
  const list = (...notifications: object[]) => ({ body: { notifications } });

  async function openList(replies: Parameters<typeof renderApp>[1]) {
    const app = await open({ [NOTI_COUNT]: [count(2)], [READ]: [{ body: { message: '읽음 처리되었습니다.' } }], ...replies });
    await waitFor(() => expect(shown('notiBadge')).toBe('2'));
    await app.user.click(screen.getByRole('button', { name: /알림/ }));
    return app;
  }

  it('목록을 보이고 읽음 처리한 뒤 배지를 지운다', async () => {
    const { sent } = await openList({
      [LIST]: [list(
        row({}),
        row({ id: 2, type: 'COMMENT', read: true, postId: 9, postImageUrl: '/t.jpg', commentContent: '멋지다',
          message: '회원님의 게시글에 댓글을 남겼습니다.' }),
      )],
    });

    await waitFor(() => expect(shown('notiBadge')).toBeNull());
    const rows = [...document.querySelectorAll('.noti-row')];
    expect(rows.map((item) => item.className)).toEqual(['noti-row unread', 'noti-row']);
    expect(rows[0].querySelector('.noti-text')!.textContent).toBe('friend 회원님을 팔로우하기 시작했습니다.');
    expect(rows[0].querySelector('.noti-time')!.textContent).toBe('방금 전');
    expect(rows[0].querySelector('.noti-avatar')!.getAttribute('src')).toBe('/images/default-profile.svg');
    expect(rows[0].querySelector('.noti-thumb')).toBeNull();
    expect(rows[1].querySelector('.noti-preview')!.textContent).toBe('멋지다');
    expect(rows[1].querySelector('.noti-thumb')!.getAttribute('src')).toBe('/t.jpg');
    expect(sent(READ)).toHaveLength(1);
  });

  it('알림이 없어도 읽음 처리한다', async () => {
    const { sent } = await openList({ [LIST]: [list()] });

    expect(await screen.findByText('아직 받은 알림이 없습니다.')).toBeTruthy();
    await waitFor(() => expect(sent(READ)).toHaveLength(1));
  });

  it('목록을 못 받으면 읽음 처리하지 않고 배지를 남긴다', async () => {
    const { sent } = await openList({ [LIST]: [{ status: 503, body: { message: '오류' } }] });

    expect(await screen.findByText('알림을 불러오지 못했습니다.')).toBeTruthy();
    expect(sent(READ)).toHaveLength(0);
    expect(shown('notiBadge')).toBe('2');
  });

  it('읽음 처리가 실패하면 배지를 남긴다', async () => {
    // 실패해도 화면은 그대로라, 응답 본문을 다 읽은 것으로 처리가 끝났는지 안다
    const json = vi.spyOn(Response.prototype, 'json');
    await openList({ [LIST]: [list()], [READ]: [{ status: 503, body: { message: '오류' } }] });

    const read = () => json.mock.contexts.findIndex((response) => (response as Response).status === 503);
    await waitFor(() => expect(read()).not.toBe(-1));
    await act(() => json.mock.results[read()].value);
    expect(shown('notiBadge')).toBe('2');
  });

  it('다시 열면 불러오는 중부터 새로 받는다', async () => {
    const { user } = await openList({ [LIST]: [list(), new Promise<never>(() => {})] });
    await screen.findByText('아직 받은 알림이 없습니다.');

    await user.click(screen.getByRole('button', { name: /알림/ }));
    await user.click(screen.getByRole('button', { name: /알림/ }));

    expect(screen.getByText('불러오는 중…')).toBeTruthy();
  });

  it.each([
    [{}, '/profile/3'],
    [{ type: 'POST_LIKE', postId: 9 }, '/#post-9'],
  ])('줄을 누르면 닫고 이동한다 %o', async (over, path) => {
    const { user, location } = await openList({ [LIST]: [list(row(over))] });

    await user.click(await screen.findByText('friend'));

    expect(location.href).toBe(path);
    expect(document.getElementById('notiDropdown')!.style.display).toBe('none');
  });
});
