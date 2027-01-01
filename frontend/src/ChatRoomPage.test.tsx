import { act, createEvent, fireEvent, screen, waitFor, within } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { deferred, loggedIn, renderApp } from './testApp';

const COUNT = 'GET /api/chats/unread-count';
const PARTNER = 'GET /api/chats/3';
const MESSAGES = 'GET /api/chats/3/messages';
const SEND = 'POST /api/chats/3/messages';
const READ = 'POST /api/chats/3/read';

const ME = 7;
const OTHER = 9;
const message = (id: number, over: object = {}) => ({
  id, roomId: 3, senderId: OTHER, content: `글${id}`,
  createdAt: `2020-01-01T10:00:${String(id).padStart(2, '0')}`, read: false, edited: false, deleted: false, ...over,
});
const mine = (id: number, over: object = {}) => message(id, { senderId: ME, ...over });
/** API처럼 최신순으로 준다 */
const page = (list: object[], hasNext = false) => ({ body: { messages: [...list].reverse(), hasNext } });
const partner = { partnerId: OTHER, partnerUsername: 'friend', partnerProfileImageUrl: null, maxMessageLength: 1000 };

const box = () => document.getElementById('chatMessages')!;
const shown = () => [...box().querySelectorAll('.chat-msg .chat-bubble')].map((el) => el.textContent);
const msg = (id: number) => box().querySelector<HTMLElement>(`.chat-msg[data-id="${id}"]`)!;
const rows = () => [...box().querySelectorAll('.chat-day, .chat-msg .chat-bubble')].map((el) => el.textContent);
const input = () => document.getElementById('chatInput') as HTMLInputElement;
const sendButton = () => screen.getByRole('button', { name: '보내기' }) as HTMLButtonElement;
const menu = () => document.getElementById('chatMsgMenu')!;
const modal = () => document.getElementById('chatEditModal')!;

function open(replies: Parameters<typeof renderApp>[1] = {}) {
  return renderApp('/chat/3', {
    ...loggedIn(),
    [PARTNER]: [{ body: partner }],
    [MESSAGES]: [page([])],
    [READ]: [{ body: { success: true } }],
    ...replies,
  });
}

async function openWith(list: object[], replies: Parameters<typeof renderApp>[1] = {}) {
  const app = open({ [MESSAGES]: [page(list)], ...replies });
  await waitFor(() => expect(shown()).toHaveLength(list.length));
  return app;
}

const push = (app: ReturnType<typeof open>, data: object) => act(() => app.sockets[0].receive(data));

/** jsdom은 배치를 하지 않아 스크롤 값이 없다. 말풍선 하나를 100px로 친다 */
function fakeScroll() {
  const el = box();
  const scroll = { top: 0 };
  Object.defineProperties(el, {
    scrollHeight: { get: () => el.querySelectorAll('.chat-msg').length * 100 },
    clientHeight: { value: 100 },
    scrollTop: { get: () => scroll.top, set: (top: number) => { scroll.top = top; } },
  });
  return scroll;
}

describe('대화방 첫 화면', () => {
  it('메시지를 보낸 순서로 그리고, 읽음과 수정과 삭제를 표시하고, 읽음 처리한 뒤 배지를 다시 센다', async () => {
    const app = await openWith([
      message(1),
      mine(2, { read: true }),
      mine(3, { edited: true }),
      mine(4, { content: '', deleted: true }),
    ], { [COUNT]: [{ body: { count: 1 } }, { body: { count: 0 } }] });

    expect(shown()).toEqual(['글1', '글2', '글3', '삭제된 메시지입니다.']);
    expect(msg(1).className).toBe('chat-msg theirs');
    expect(msg(2).className).toBe('chat-msg mine');
    expect(msg(1).querySelector('.chat-read-check')).toBeNull();
    expect(msg(2).querySelector('.chat-read-check')!.className).toBe('chat-read-check on');
    expect(msg(2).querySelector('.chat-read-check')!.getAttribute('aria-label')).toBe('읽음');
    expect(msg(3).querySelector('.chat-read-check')!.className).toBe('chat-read-check');
    expect(msg(3).querySelector('.chat-read-check')!.getAttribute('aria-hidden')).toBe('true');
    expect(msg(4).querySelector('.chat-read-check')).toBeNull();
    expect(msg(4).querySelector('.chat-bubble')!.className).toBe('chat-bubble deleted');
    expect(msg(1).querySelector('.chat-msg-time')!.textContent).toBe('오전 10:00');
    expect(msg(3).querySelector('.chat-msg-time')!.textContent).toBe('오전 10:00 (수정됨)');
    expect(box().querySelector('.chat-load-prev')!.getAttribute('style')).toBe('display: none;');
    await waitFor(() => expect(app.sent(READ)).toHaveLength(1));
    await waitFor(() => expect(app.sent(COUNT)).toHaveLength(2));
  });

  it('상대 정보를 받기 전에는 자리만 두고, 받으면 프로필 링크를 보이고 입력 제한을 건다', async () => {
    const reply = deferred();
    open({ [PARTNER]: [reply.promise] });
    await screen.findByRole('link', { name: '목록으로' });
    const link = document.getElementById('chatPartner') as HTMLAnchorElement;
    expect(link.style.visibility).toBe('hidden');
    expect(input().hasAttribute('maxlength')).toBe(false);

    await act(async () => reply.reply({ body: { ...partner, maxMessageLength: 20 } }));

    await waitFor(() => expect(link.style.visibility).toBe(''));
    expect(link.getAttribute('href')).toBe('/profile/9');
    expect(link.querySelector('.chat-partner-name')!.textContent).toBe('friend');
    expect(link.querySelector('img')!.getAttribute('src')).toBe('/images/default-profile.svg');
    expect(input().maxLength).toBe(20);
    expect((document.getElementById('chatEditInput') as HTMLTextAreaElement).maxLength).toBe(20);
  });

  it.each([403, 404])('볼 수 없는 방(%i)이면 목록으로 보낸다', async (status) => {
    open({
      [PARTNER]: [{ status, body: { message: '없음' } }],
      'GET /api/chats': [{ body: { rooms: [] } }],
    });

    expect(await screen.findByText(/아직 대화가 없습니다\./)).toBeTruthy();
  });

  it('상대 정보만 실패하면 비워 두고 대화는 계속 쓴다', async () => {
    await openWith([message(1)], { [PARTNER]: [{ status: 500, body: {} }] });

    expect(document.getElementById('chatPartner')!.style.visibility).toBe('hidden');
    expect(shown()).toEqual(['글1']);
  });

  it('DM API가 모두 실패해도 화면은 그려지고 안내한다', async () => {
    const down = { status: 502, body: {} };
    const app = open({ [PARTNER]: [down], [MESSAGES]: [down], [COUNT]: [down] });

    expect(await screen.findByText('메시지를 불러오지 못했습니다.')).toBeTruthy();
    expect(screen.getByRole('link', { name: '목록으로' }).getAttribute('href')).toBe('/chat');
    expect(input()).toBeTruthy();
    expect(screen.queryByRole('button', { name: '이전 메시지 보기' })).toBeNull();
    expect(app.sent(READ)).toHaveLength(0);
  });

  it('날짜가 바뀌는 메시지 앞에 구분선을 넣는다', async () => {
    await openWith([
      message(1, { createdAt: '2020-01-01T23:59:00' }),
      message(2, { createdAt: '2020-01-02T00:01:00' }),
      message(3, { createdAt: '2020-01-02T00:02:00' }),
    ]);

    expect(rows()).toEqual(['2020년 1월 1일 수요일', '글1', '2020년 1월 2일 목요일', '글2', '글3']);
  });

  it('맨 아래를 보인다', async () => {
    const reply = deferred();
    open({ [MESSAGES]: [reply.promise] });
    await screen.findByRole('link', { name: '목록으로' });
    const scroll = fakeScroll();

    await act(async () => reply.reply(page([message(1), message(2), message(3)])));

    await waitFor(() => expect(scroll.top).toBe(300));
  });
});

describe('보내기', () => {
  async function type(replies: Parameters<typeof renderApp>[1], text = '  안녕  ') {
    const app = await openWith([message(1)], replies);
    expect(sendButton().disabled).toBe(true);
    await app.user.type(input(), text);
    expect(sendButton().disabled).toBe(false);
    return app;
  }

  it('앞뒤 공백을 빼고 보낸 뒤 붙이고, 입력란을 비우고 초점을 두고, 빛 점을 날린다', async () => {
    const app = await type({ [SEND]: [{ body: mine(2, { content: '안녕' }) }] });

    await app.user.click(sendButton());

    await waitFor(() => expect(shown()).toEqual(['글1', '안녕']));
    expect(JSON.parse(app.sent(SEND)[0] as string)).toEqual({ content: '안녕' });
    expect(input().value).toBe('');
    expect(sendButton().disabled).toBe(true);
    expect(document.activeElement).toBe(input());
    expect(document.querySelectorAll('.chat-send-spark')).toHaveLength(1);
  });

  it('휴대폰 폭에서는 효과가 없다', async () => {
    vi.stubGlobal('innerWidth', 375);
    const app = await type({ [SEND]: [{ body: mine(2, { content: '안녕' }) }] });

    await app.user.click(sendButton());

    await waitFor(() => expect(shown()).toEqual(['글1', '안녕']));
    expect(document.querySelectorAll('.chat-send-spark')).toHaveLength(0);
  });

  it('보내는 중에는 버튼을 비활성화하고 한 번만 보낸다', async () => {
    const app = await type({ [SEND]: [new Promise<never>(() => {})] });

    await app.user.click(sendButton());
    expect(sendButton().disabled).toBe(true);
    await app.user.type(input(), '{Enter}');

    expect(app.sent(SEND)).toHaveLength(1);
  });

  it.each([
    [{ status: 403, body: { message: '보낼 수 없는 상대입니다.' } }, '보낼 수 없는 상대입니다.'],
    [new TypeError('연결 실패'), '메시지를 보내지 못했습니다.'],
  ])('실패하면 입력을 남기고 안내한다', async (reply, toast) => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    const app = await type({ [SEND]: [reply] }, '안녕');

    await app.user.click(sendButton());

    expect(await screen.findByText(toast)).toBeTruthy();
    expect(input().value).toBe('안녕');
    expect(sendButton().disabled).toBe(false);
    expect(document.activeElement).toBe(input());
    expect(shown()).toEqual(['글1']);
    expect(document.querySelectorAll('.chat-send-spark')).toHaveLength(0);
  });

  it('폴링이 전송 응답보다 먼저 같은 메시지를 가져와도 한 번만 보인다', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const reply = deferred();
    const app = await type({ [MESSAGES]: [page([message(1)]), page([message(1), mine(2)])], [SEND]: [reply.promise] });
    await app.user.click(sendButton());

    await act(() => vi.advanceTimersByTimeAsync(3000));
    await waitFor(() => expect(shown()).toEqual(['글1', '글2']));
    await act(async () => reply.reply({ body: mine(2) }));

    await waitFor(() => expect(input().value).toBe(''));
    expect(shown()).toEqual(['글1', '글2']);
  });

  it('보낸 뒤에는 위를 보고 있어도 맨 아래로 간다', async () => {
    const app = await type({ [SEND]: [{ body: mine(2) }] }, '안녕');
    const scroll = fakeScroll();

    await app.user.click(sendButton());

    await waitFor(() => expect(scroll.top).toBe(200));
  });
});

describe('실시간 수신', () => {
  it('이 방의 상대 메시지는 붙이고 읽음 처리한다. 내 메시지와 다른 방의 것은 무시한다', async () => {
    const app = await openWith([message(1)]);
    await waitFor(() => expect(app.sent(READ)).toHaveLength(1));

    push(app, { type: 'chat-message', message: mine(2) });
    push(app, { type: 'chat-message', message: message(3, { roomId: 4 }) });
    expect(shown()).toEqual(['글1']);
    expect(app.sent(READ)).toHaveLength(1);

    push(app, { type: 'chat-message', message: message(4) });
    expect(shown()).toEqual(['글1', '글4']);
    await waitFor(() => expect(app.sent(READ)).toHaveLength(2));
  });

  it('늦게 도착한 앞 메시지는 보낸 순서의 자리에 넣고 구분선을 하나만 둔다', async () => {
    const app = await openWith([message(2, { createdAt: '2020-01-02T00:00:01' })]);

    push(app, { type: 'chat-message', message: message(1, { createdAt: '2020-01-02T00:00:00' }) });

    expect(rows()).toEqual(['2020년 1월 2일 목요일', '글1', '글2']);
  });

  it.each([
    [200, 400],
    [100, 100],
  ])('아래에서 80px 안일 때만 따라 내려간다 (%i)', async (before, after) => {
    const app = await openWith([message(1), message(2), message(3)]);
    const scroll = fakeScroll();
    scroll.top = before;

    push(app, { type: 'chat-message', message: message(4) });

    expect(scroll.top).toBe(after);
  });

  it('상대가 읽으면 받은 id의 내 메시지만 켜고 그때만 빛이 퍼지며, 열린 메뉴를 닫는다', async () => {
    const app = await openWith([mine(1, { read: true }), mine(2), mine(3)]);
    fireEvent.contextMenu(msg(2));
    expect(menu().style.display).toBe('block');

    push(app, { type: 'chat-read', roomId: 4, messageIds: [2] });
    expect(msg(2).querySelector('.on')).toBeNull();

    push(app, { type: 'chat-read', roomId: 3, messageIds: [2] });

    expect(msg(1).querySelector('.chat-read-check')!.className).toBe('chat-read-check on');
    expect(msg(2).querySelector('.chat-read-check')!.className).toBe('chat-read-check on lit');
    expect(msg(3).querySelector('.chat-read-check')!.className).toBe('chat-read-check');
    expect(msg(2).dataset.read).toBe('true');
    expect(menu().style.display).toBe('none');
    // 읽힌 메시지는 수정, 삭제할 수 없다
    fireEvent.contextMenu(msg(2));
    expect(menu().style.display).toBe('none');
  });

  it('상대가 수정하거나 삭제하면 화면에 있는 것만 바꾼다', async () => {
    const app = await openWith([message(1), message(2)]);

    push(app, { type: 'chat-message-updated', message: message(1, { content: '고침', edited: true }) });
    push(app, { type: 'chat-message-updated', message: message(2, { content: '', deleted: true }) });
    push(app, { type: 'chat-message-updated', message: message(9) });

    expect(shown()).toEqual(['고침', '삭제된 메시지입니다.']);
    expect(msg(1).querySelector('.chat-msg-time')!.textContent).toContain('(수정됨)');
  });
});

describe('소켓이 끊긴 동안', () => {
  it('3초마다 최신 메시지를 받아 맞추고, 새 상대 메시지가 있으면 읽음 처리한다', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const app = await openWith([message(1), mine(2)], {
      [MESSAGES]: [
        page([message(1), mine(2)]),
        page([message(1, { content: '고침', edited: true }), mine(2, { read: true })]),
        page([message(1, { content: '고침', edited: true }), mine(2, { read: true }), message(3)]),
      ],
    });
    await waitFor(() => expect(app.sent(READ)).toHaveLength(1));

    await act(() => vi.advanceTimersByTimeAsync(3000));
    await waitFor(() => expect(shown()).toEqual(['고침', '글2']));
    // 폴링으로 알게 된 읽음에는 빛이 퍼지지 않는다
    expect(msg(2).querySelector('.chat-read-check')!.className).toBe('chat-read-check on');
    expect(app.sent(READ)).toHaveLength(1);

    await act(() => vi.advanceTimersByTimeAsync(3000));
    await waitFor(() => expect(shown()).toEqual(['고침', '글2', '글3']));
    await waitFor(() => expect(app.sent(READ)).toHaveLength(2));
  });

  it('소켓이 열려 있으면 폴링하지 않고, 다시 연결되면 한 번 맞춘다', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const app = await openWith([message(1)], { [MESSAGES]: [page([message(1)]), page([message(1), message(2)])] });
    act(() => app.sockets[0].open());

    await act(() => vi.advanceTimersByTimeAsync(9000));
    expect(app.sent(MESSAGES)).toHaveLength(1);

    act(() => app.sockets[0].close());
    await act(() => vi.advanceTimersByTimeAsync(2999));
    const before = app.sent(MESSAGES).length;
    await act(() => vi.advanceTimersByTimeAsync(1));
    act(() => app.sockets[1].open());

    await waitFor(() => expect(shown()).toEqual(['글1', '글2']));
    expect(app.sent(MESSAGES).length).toBeGreaterThan(before);
  });

  it('화면을 떠나면 폴링을 멈춘다', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const app = await openWith([message(1)], { 'GET /api/chats': [{ body: { rooms: [] } }] });

    await app.user.click(screen.getByRole('link', { name: '목록으로' }));
    await act(() => vi.advanceTimersByTimeAsync(9000));

    expect(app.sent(MESSAGES)).toHaveLength(1);
  });
});

describe('이전 메시지', () => {
  const older = 'GET /api/chats/3/messages?beforeAt=2020-01-01T10%3A00%3A03&beforeId=3';

  it('맨 위 메시지보다 먼저 보낸 것을 위에 붙이고 보던 위치를 지킨다', async () => {
    const app = open({
      [MESSAGES]: [page([message(3), message(4)], true)],
      [older]: [page([message(1), message(2)])],
    });
    const button = await screen.findByRole('button', { name: '이전 메시지 보기' });
    const scroll = fakeScroll();

    await app.user.click(button);

    await waitFor(() => expect(shown()).toEqual(['글1', '글2', '글3', '글4']));
    expect(scroll.top).toBe(200);
    expect(rows()[0]).toBe('2020년 1월 1일 수요일');
    expect(rows().filter((row) => row!.includes('요일'))).toHaveLength(1);
    expect(box().querySelector<HTMLElement>('.chat-load-prev')!.style.display).toBe('none');
  });

  it('실패하면 그대로 두고 다시 누를 수 있다', async () => {
    const app = open({
      [MESSAGES]: [page([message(3)], true)],
      [older]: [{ status: 500, body: {} }, page([message(2)])],
    });
    const button = await screen.findByRole('button', { name: '이전 메시지 보기' });

    await app.user.click(button);
    expect(shown()).toEqual(['글3']);
    await app.user.click(button);

    await waitFor(() => expect(shown()).toEqual(['글2', '글3']));
  });
});

describe('수정과 삭제', () => {
  const EDIT = 'PUT /api/chats/messages/2';
  const DELETE = 'DELETE /api/chats/messages/2';
  const list = [message(1), mine(2), mine(3, { read: true }), mine(4, { content: '', deleted: true })];

  async function openMenu(replies: Parameters<typeof renderApp>[1] = {}) {
    const app = await openWith(list, { 'GET /api/chats': [{ body: { rooms: [] } }], ...replies });
    fireEvent.contextMenu(msg(2));
    expect(menu().style.display).toBe('block');
    return app;
  }

  it('읽히지 않고 삭제되지 않은 내 메시지에서만 메뉴를 열고, 기본 메뉴를 막는다', async () => {
    await openWith(list);

    for (const id of [1, 3, 4]) {
      const event = createEvent.contextMenu(msg(id));
      fireEvent(msg(id), event);
      expect(event.defaultPrevented).toBe(false);
      expect(menu().style.display).toBe('none');
    }
    const event = createEvent.contextMenu(msg(2));
    fireEvent(msg(2), event);
    expect(event.defaultPrevented).toBe(true);
    expect(menu().style.display).toBe('block');
  });

  it('메뉴가 대화방 밖으로 나가지 않게 위치를 당긴다', async () => {
    await openWith(list);
    menu().parentElement!.getBoundingClientRect = () => ({ left: 100, top: 50, width: 400, height: 500 }) as DOMRect;
    Object.defineProperties(menu(), { offsetWidth: { value: 96 }, offsetHeight: { value: 70 } });

    fireEvent.contextMenu(msg(2), { clientX: 490, clientY: 40 });

    expect(menu().style.left).toBe('296px');
    expect(menu().style.top).toBe('8px');
  });

  it('스크롤하면 메뉴를 닫는다', async () => {
    await openMenu();

    fireEvent.scroll(box());

    expect(menu().style.display).toBe('none');
  });

  it('화면을 떠나면 열린 메뉴를 닫는다', async () => {
    const { unmount } = await openMenu();
    const left = menu();

    // 링크 클릭은 dropdown.js의 바깥 클릭으로도 닫혀서, 클릭 없이 떠난다(뒤로 가기)
    unmount();

    expect(left.style.display).toBe('none');
  });

  it('수정은 내용을 채운 창에서 저장하면 반영하고 닫는다', async () => {
    const { user, sent } = await openMenu({ [EDIT]: [{ body: mine(2, { content: '고침', edited: true }) }] });

    await user.click(screen.getByRole('button', { name: '수정' }));
    const area = document.getElementById('chatEditInput') as HTMLTextAreaElement;
    expect(modal().style.display).toBe('flex');
    expect(menu().style.display).toBe('none');
    expect(area.value).toBe('글2');
    expect(document.activeElement).toBe(area);

    await user.clear(area);
    await user.type(area, ' 고침 ');
    await user.click(screen.getByRole('button', { name: '저장' }));

    await waitFor(() => expect(modal().style.display).toBe('none'));
    expect(JSON.parse(sent(EDIT)[0] as string)).toEqual({ content: '고침' });
    expect(shown()[1]).toBe('고침');
  });

  it('수정 내용이 비면 요청하지 않고, 실패하면 창을 남기고, 취소하면 닫는다', async () => {
    const { user, sent } = await openMenu({ [EDIT]: [{ status: 400, body: { message: '상대가 읽은 메시지입니다.' } }] });
    await user.click(screen.getByRole('button', { name: '수정' }));
    const area = document.getElementById('chatEditInput') as HTMLTextAreaElement;

    await user.clear(area);
    await user.click(screen.getByRole('button', { name: '저장' }));
    expect(await screen.findByText('메시지 내용을 입력해주세요.')).toBeTruthy();
    expect(sent(EDIT)).toHaveLength(0);

    await user.type(area, '고침');
    await user.click(screen.getByRole('button', { name: '저장' }));
    expect(await screen.findByText('상대가 읽은 메시지입니다.')).toBeTruthy();
    expect(modal().style.display).toBe('flex');

    await user.click(within(modal()).getByRole('button', { name: '취소' }));
    expect(modal().style.display).toBe('none');
    expect(shown()[1]).toBe('글2');
  });

  it('수정 응답을 기다리는 동안 읽히면 늦게 온 응답이 읽음 표시를 끄지 않는다', async () => {
    const reply = deferred();
    const app = await openMenu({ [EDIT]: [reply.promise] });
    await app.user.click(screen.getByRole('button', { name: '수정' }));
    await app.user.click(screen.getByRole('button', { name: '저장' }));

    push(app, { type: 'chat-read', roomId: 3, messageIds: [2] });
    await act(async () => reply.reply({ body: mine(2, { content: '고침', edited: true }) }));

    await waitFor(() => expect(shown()[1]).toBe('고침'));
    expect(msg(2).querySelector('.chat-read-check')!.className).toBe('chat-read-check on lit');
    expect(msg(2).dataset.read).toBe('true');
  });

  async function askDelete(replies: Parameters<typeof renderApp>[1]) {
    const app = await openMenu(replies);
    await app.user.click(screen.getByRole('button', { name: '삭제' }));
    expect(screen.getByText('이 메시지를 삭제할까요?')).toBeTruthy();
    expect(menu().style.display).toBe('none');
    return app;
  }

  const confirm = () => document.querySelector<HTMLButtonElement>('#confirmModal .cm-ok')!;

  it('삭제를 확인하면 요청하고 삭제된 메시지로 바꾼다', async () => {
    const { user, sent } = await askDelete({ [DELETE]: [{ body: mine(2, { content: '', deleted: true }) }] });

    await user.click(confirm());

    await waitFor(() => expect(shown()[1]).toBe('삭제된 메시지입니다.'));
    expect(sent(DELETE)).toHaveLength(1);
  });

  it('삭제를 취소하면 요청하지 않는다', async () => {
    const { user, sent } = await askDelete({});

    await user.click(document.querySelector<HTMLButtonElement>('#confirmModal .cm-cancel')!);

    expect(sent(DELETE)).toHaveLength(0);
  });

  it('삭제가 실패하면 서버 문구를 보이고 그대로 둔다', async () => {
    const { user } = await askDelete({ [DELETE]: [{ status: 400, body: { message: '삭제할 수 없습니다.' } }] });

    await user.click(confirm());

    expect(await screen.findByText('삭제할 수 없습니다.')).toBeTruthy();
    expect(shown()[1]).toBe('글2');
  });
});

describe('화면을 떠난 뒤 온 응답', () => {
  const leave = async (user: ReturnType<typeof open>['user']) => {
    await user.click(screen.getByRole('link', { name: '목록으로' }));
    await screen.findByText(/아직 대화가 없습니다\./);
  };
  const rooms = { 'GET /api/chats': [{ body: { rooms: [] } }] };

  it('전송 실패를 알리지 않는다', async () => {
    const reply = deferred();
    const app = await openWith([message(1)], { ...rooms, [SEND]: [reply.promise] });
    await app.user.type(input(), '안녕');
    await app.user.click(sendButton());
    await leave(app.user);

    await act(async () => reply.reply({ status: 500, body: { message: '전송 실패' } }));
    await act(() => new Promise((resolve) => setTimeout(resolve)));

    expect(screen.queryByText('전송 실패')).toBeNull();
  });

  it('첫 메시지와 상대 정보가 늦게 와도 읽음 처리하거나 이동시키지 않는다', async () => {
    const messages = deferred();
    const who = deferred();
    const app = open({ ...rooms, [MESSAGES]: [messages.promise], [PARTNER]: [who.promise] });
    await screen.findByRole('link', { name: '목록으로' });
    await leave(app.user);

    await act(async () => {
      messages.reply(page([message(1)]));
      who.reply({ status: 404, body: {} });
    });
    await act(() => new Promise((resolve) => setTimeout(resolve)));

    expect(app.sent(READ)).toHaveLength(0);
    expect(app.location.replace).not.toHaveBeenCalled();
  });
});
