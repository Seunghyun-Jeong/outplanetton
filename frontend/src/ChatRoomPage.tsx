import { useQuery } from '@tanstack/react-query';
import { type FormEvent, Fragment, type MouseEvent, useEffect, useReducer, useRef, useState } from 'react';
import { flushSync } from 'react-dom';
import { Link, Navigate, useParams } from 'react-router';
import { api, ApiError, errorMessage, useMe } from './api';
import { chatReducer, initialChat } from './chatMessages';
import { usePush } from './PushProvider';
import { ROUTES } from './routes';

interface Partner {
  partnerId: number;
  partnerUsername: string;
  partnerProfileImageUrl: string | null;
  maxMessageLength: number;
}

interface MessagePage {
  messages: ChatMessage[];
  hasNext: boolean;
}

export function ChatRoomPage() {
  const { roomId } = useParams();
  if (!/^\d+$/.test(roomId!)) return <Navigate to={ROUTES.chat} replace />;
  return <ChatRoom roomId={Number(roomId)} />;
}

const dmApi = <T,>(url: string, method = 'GET', body?: object) =>
  api<T>(url, {
    method,
    ...(body && { headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) }),
  }, window.dmFetch);

function timeShort(iso: string) {
  const date = new Date(iso);
  const hour = date.getHours();
  return `${hour < 12 ? '오전' : '오후'} ${hour % 12 || 12}:${String(date.getMinutes()).padStart(2, '0')}`;
}

function ChatRoom({ roomId }: { roomId: number }) {
  const myId = useMe().data!.id;
  const { subscribe, isOpen, reloadChatBadge } = usePush();
  const [chat, dispatch] = useReducer(chatReducer, initialChat);
  const [draft, setDraft] = useState('');
  const [sending, setSending] = useState(false);
  const [editing, setEditing] = useState({ open: false, id: 0, content: '' });
  const box = useRef<HTMLDivElement>(null);
  const input = useRef<HTMLInputElement>(null);
  const editInput = useRef<HTMLTextAreaElement>(null);
  const menu = useRef<HTMLDivElement>(null);
  const targetId = useRef<number>(null); // 메뉴가 열린 대상 메시지 id
  // 화면을 떠난 뒤 늦게 온 응답은 버린다
  const alive = useRef(true);

  const partner = useQuery({
    queryKey: ['chat-partner', roomId],
    queryFn: () => dmApi<Partner>(`/api/chats/${roomId}`),
    gcTime: 0,
  });

  const find = (id: number) => box.current!.querySelector<HTMLElement>(`.chat-msg[data-id="${id}"]`);

  function scrollToBottom() {
    box.current!.scrollTop = box.current!.scrollHeight;
  }

  function closeMenu() {
    window.dropdown.close(menu.current!);
  }

  // before가 없으면 최신 메시지, 있으면 그 메시지보다 먼저 보낸 것부터 받는다.
  // 페이지 번호로 받으면 방을 연 뒤 오간 메시지만큼 밀려서 이미 보이는 메시지가 다시 붙는다
  async function fetchPage(before?: ChatMessage) {
    const cursor = before ? `?beforeAt=${encodeURIComponent(before.createdAt)}&beforeId=${before.id}` : '';
    const page = await dmApi<MessagePage>(`/api/chats/${roomId}/messages${cursor}`);
    return { messages: page.messages.slice().reverse(), hasPrev: page.hasNext };
  }

  async function markRead() {
    try {
      await window.dmFetch(`/api/chats/${roomId}/read`, { method: 'POST' });
      reloadChatBadge();
    } catch { /* 읽음 처리는 실패해도 조용히 넘어간다 */ }
  }

  // 받은 메시지는 맨 아래 근처를 보고 있을 때만 따라 내려간다
  function receive(messages: ChatMessage[]) {
    const el = box.current!;
    const nearBottom = el.scrollHeight - el.scrollTop - el.clientHeight < 80;
    flushSync(() => dispatch({ type: 'merge', messages }));
    if (nearBottom) scrollToBottom();
  }

  async function loadFirst() {
    try {
      const page = await fetchPage();
      if (!alive.current) return;
      flushSync(() => dispatch({ type: 'page', ...page }));
      scrollToBottom();
      markRead();
    } catch {
      if (alive.current) dispatch({ type: 'loadFailed' });
    }
  }

  async function loadPrevious() {
    try {
      const page = await fetchPage(chat.messages[0]);
      if (!alive.current) return;
      const height = box.current!.scrollHeight;
      flushSync(() => dispatch({ type: 'page', ...page }));
      box.current!.scrollTop = box.current!.scrollHeight - height;
    } catch { /* 실패 시 버튼을 다시 누르면 된다 */ }
  }

  // 수정, 삭제, 읽음은 id가 바뀌지 않으므로 새 id만 붙이지 않고 최신 페이지 전체를 합친다
  async function resync() {
    try {
      const { messages } = await fetchPage();
      if (!alive.current) return;
      const fresh = messages.filter((message) => !find(message.id));
      if (fresh.length === 0) {
        dispatch({ type: 'merge', messages });
        return;
      }
      receive(messages);
      if (fresh.some((message) => message.senderId !== myId)) markRead();
    } catch { /* 다음 기회에 다시 맞춘다 */ }
  }

  // roomId와 myId는 이 컴포넌트가 사는 동안 같아서 처음 렌더의 함수를 계속 써도 된다
  useEffect(() => {
    alive.current = true;
    const unsubscribe = subscribe({
      onMessage(data) {
        if (data.type === 'chat-message') {
          // 내 메시지는 전송 응답에서 붙인다
          if (data.message.roomId !== roomId || data.message.senderId === myId) return;
          receive([data.message]);
          markRead();
        } else if (data.type === 'chat-read' && data.roomId === roomId) {
          dispatch({ type: 'read', ids: data.messageIds, myId });
          closeMenu();
        } else if (data.type === 'chat-message-updated' && data.message.roomId === roomId) {
          dispatch({ type: 'replace', message: data.message });
        }
      },
      onReconnect: resync,
    });
    loadFirst();
    // 소켓이 끊겨 있는 동안에만 폴링으로 대신 맞춘다
    const polling = setInterval(() => {
      if (!isOpen()) resync();
    }, 3000);
    const openedMenu = menu.current!;
    return () => {
      alive.current = false;
      unsubscribe();
      clearInterval(polling);
      window.dropdown.close(openedMenu);
    };
  }, []);

  async function send(event: FormEvent) {
    event.preventDefault();
    const content = draft.trim();
    if (!content) return;
    setSending(true);
    try {
      const message = await dmApi<ChatMessage>(`/api/chats/${roomId}/messages`, 'POST', { content });
      if (!alive.current) return;
      flushSync(() => {
        dispatch({ type: 'merge', messages: [message] });
        setDraft('');
      });
      scrollToBottom();
      window.sendLight(input.current!, find(message.id)!);
    } catch (error) {
      if (alive.current) showFailure(error as Error, '메시지를 보내지 못했습니다.');
    } finally {
      if (alive.current) {
        setSending(false);
        input.current!.focus();
      }
    }
  }

  function showFailure(error: Error, fallback: string) {
    window.showToast(errorMessage(error, fallback, fallback), 'error');
  }

  /** 상대가 읽기 전인 내 메시지에서만 메뉴를 연다. 나머지는 브라우저 기본 메뉴를 둔다 */
  function openMenu(event: MouseEvent, message: ChatMessage) {
    if (message.senderId !== myId || message.read || message.deleted) return;
    event.preventDefault();
    const panel = menu.current!;
    window.dropdown.open(panel, { onClose: () => { targetId.current = null; } });
    targetId.current = message.id;

    // 메뉴는 .chat-room-container 기준으로 배치되므로(offsetParent), 좌표 변환과 경계 보정 모두 같은 기준을 써야 한다
    const bounds = panel.offsetParent!.getBoundingClientRect();
    const x = Math.min(event.clientX - bounds.left, bounds.width - panel.offsetWidth - 8);
    const y = Math.min(event.clientY - bounds.top, bounds.height - panel.offsetHeight - 8);
    panel.style.left = `${Math.max(8, x)}px`;
    panel.style.top = `${Math.max(8, y)}px`;
  }

  function startEdit() {
    const message = chat.messages.find((each) => each.id === targetId.current)!;
    flushSync(() => setEditing({ open: true, id: message.id, content: message.content }));
    closeMenu();
    editInput.current!.focus();
  }

  async function saveEdit() {
    const content = editing.content.trim();
    if (!content) {
      window.showToast('메시지 내용을 입력해주세요.', 'error');
      return;
    }
    try {
      const message = await dmApi<ChatMessage>(`/api/chats/messages/${editing.id}`, 'PUT', { content });
      if (!alive.current) return;
      dispatch({ type: 'replace', message });
      setEditing((current) => ({ ...current, open: false }));
    } catch (error) {
      if (alive.current) showFailure(error as Error, '수정하지 못했습니다.');
    }
  }

  async function remove() {
    const id = targetId.current;
    closeMenu();
    if (!(await window.confirmDialog('이 메시지를 삭제할까요?')) || !alive.current) return;
    try {
      const message = await dmApi<ChatMessage>(`/api/chats/messages/${id}`, 'DELETE');
      if (alive.current) dispatch({ type: 'replace', message });
    } catch (error) {
      if (alive.current) showFailure(error as Error, '삭제하지 못했습니다.');
    }
  }

  // 볼 수 없는 방이면 목록으로 보낸다. 그 밖의 실패는 상대 정보만 비워 두고 대화는 계속 쓰게 한다
  if (partner.error instanceof ApiError && [403, 404].includes(partner.error.status)) {
    return <Navigate to={ROUTES.chat} replace />;
  }

  const now = new Date();
  const dayStarts = new Set(window.chatDays.dayStarts(chat.messages.map((message) => message.createdAt)));
  const maxLength = partner.data?.maxMessageLength;

  return (
    <>
      <div className="chat-container chat-room-container">
        <div className="chat-room-header">
          <Link to={ROUTES.chat} className="chat-back" aria-label="목록으로">
            <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" strokeWidth="2"
              strokeLinecap="round" strokeLinejoin="round">
              <polyline points="15 18 9 12 15 6" />
            </svg>
          </Link>
          {/* 상대 정보가 오기 전에도 자리는 잡아 둬야 채워질 때 다른 요소가 움직이지 않는다 */}
          <a id="chatPartner" className="chat-partner" style={{ visibility: partner.data ? undefined : 'hidden' }}
            href={partner.data && `/profile/${partner.data.partnerId}`}>
            <img className="chat-avatar" alt="프로필"
              src={partner.data && (partner.data.partnerProfileImageUrl || '/images/default-profile.svg')} />
            <span className="chat-partner-name">{partner.data?.partnerUsername}</span>
          </a>
        </div>

        <div id="chatMessages" className="chat-messages" ref={box} onScroll={closeMenu}>
          {chat.loadFailed ? <div className="chat-empty">메시지를 불러오지 못했습니다.</div> : (
            <button id="chatLoadPrev" className="chat-load-prev" style={{ display: chat.hasPrev ? 'block' : 'none' }}
              onClick={loadPrevious}>
              이전 메시지 보기
            </button>
          )}
          {chat.messages.map((message, index) => {
            const mine = message.senderId === myId;
            return (
              <Fragment key={message.id}>
                {dayStarts.has(index) && (
                  <div className="chat-day">{window.chatDays.dayLabel(message.createdAt, now)}</div>
                )}
                <div className={mine ? 'chat-msg mine' : 'chat-msg theirs'} data-id={message.id}
                  data-created-at={message.createdAt} data-read={message.read} data-deleted={message.deleted}
                  onContextMenu={(event) => openMenu(event, message)}>
                  <div className={message.deleted ? 'chat-bubble deleted' : 'chat-bubble'}>
                    {message.deleted ? '삭제된 메시지입니다.' : message.content}
                  </div>
                  {mine && !message.deleted && (
                    <ReadCheck read={message.read} lit={chat.lit.includes(message.id)} />
                  )}
                  <span className="chat-msg-time">
                    {timeShort(message.createdAt) + (message.edited && !message.deleted ? ' (수정됨)' : '')}
                  </span>
                </div>
              </Fragment>
            );
          })}
        </div>

        {/* 내 메시지 우클릭 메뉴. 여닫기는 dropdown.js가 맡는다 */}
        <div id="chatMsgMenu" className="chat-msg-menu" style={{ display: 'none' }} ref={menu}>
          <button type="button" id="chatEditBtn" className="chat-msg-menu-item edit" onClick={startEdit}>수정</button>
          <button type="button" id="chatDeleteBtn" className="chat-msg-menu-item delete" onClick={remove}>삭제</button>
        </div>

        <form id="chatSendForm" className="chat-send-form" autoComplete="off" onSubmit={send}>
          <input type="text" id="chatInput" className="chat-input" placeholder="메시지 입력…" aria-label="메시지"
            maxLength={maxLength} ref={input} value={draft} onChange={(event) => setDraft(event.target.value)} />
          <button type="submit" id="chatSendBtn" className="chat-send-btn" disabled={sending || !draft.trim()}>
            보내기
          </button>
        </form>
      </div>

      {/* 댓글 수정 모달과 같은 ce-* 스타일을 재사용한다 */}
      <div id="chatEditModal" className="ce-backdrop" style={{ display: editing.open ? 'flex' : 'none' }}>
        <div className="ce-box">
          <div className="ce-title">메시지 수정</div>
          <textarea id="chatEditInput" className="ce-input" rows={3} maxLength={maxLength} ref={editInput}
            value={editing.content}
            onChange={(event) => setEditing({ ...editing, content: event.target.value })} />
          <div className="ce-actions">
            <button id="chatEditCancel" className="ce-btn ce-cancel"
              onClick={() => setEditing({ ...editing, open: false })}>취소</button>
            <button id="chatEditSave" className="ce-btn ce-save" onClick={saveEdit}>저장</button>
          </div>
        </div>
      </div>
    </>
  );
}

// 641px 이상에서는 안 읽힌 표시도 보이므로, "읽음"은 읽힌 것에만 붙여 스크린 리더에 잘못 전달되지 않게 한다
function ReadCheck({ read, lit }: { read: boolean; lit: boolean }) {
  return (
    <span className={read ? (lit ? 'chat-read-check on lit' : 'chat-read-check on') : 'chat-read-check'}
      {...(read ? { role: 'img', 'aria-label': '읽음' } : { 'aria-hidden': true })}>
      <svg viewBox="0 0 24 24" width="9" height="9" fill="none" stroke="currentColor" strokeWidth="4"
        strokeLinecap="round" strokeLinejoin="round">
        <polyline points="20 6 9 17 4 12" />
      </svg>
    </span>
  );
}
