// 채팅: 헤더 배지 + 목록 페이지 + 대화방 페이지
// 새 메시지 수신은 WebSocket 푸시가 기본이고, 소켓이 끊긴 동안에만 폴링으로 보완한다.
(function () {
  'use strict';

  function timeShort(iso) {
    const d = new Date(iso);
    if (isNaN(d.getTime())) return '';
    const h = d.getHours();
    const ampm = h < 12 ? '오전' : '오후';
    const h12 = h % 12 === 0 ? 12 : h % 12;
    return ampm + ' ' + h12 + ':' + String(d.getMinutes()).padStart(2, '0');
  }

  function escapeHtml(s) {
    const div = document.createElement('div');
    div.textContent = s;
    return div.innerHTML;
  }

  const CHECK_ICON = '<svg viewBox="0 0 24 24" width="9" height="9" fill="none" stroke="currentColor" stroke-width="4" stroke-linecap="round" stroke-linejoin="round"><polyline points="20 6 9 17 4 12"/></svg>';

  // 641px 이상에서는 안 읽힌 표시도 보이므로, "읽음"은 읽힌 것에만 붙여 스크린 리더에 잘못 전달되지 않게 한다
  function readCheckHtml(read) {
    return read
      ? `<span class="chat-read-check on" role="img" aria-label="읽음">${CHECK_ICON}</span>`
      : `<span class="chat-read-check" aria-hidden="true">${CHECK_ICON}</span>`;
  }

  const badgeEl = document.getElementById('chatBadge');
  const badge = badgeEl && createBadge(badgeEl, '/api/chats/unread-count', dmFetch);
  const loadBadge = badge && coalesceCalls(badge.load);

  // 배지 요소가 있다 = 로그인 상태다. 어느 페이지에 있든 연결해서
  // 배지와 (채팅 페이지라면) 화면을 실시간으로 갱신한다.
  let socket = null;
  let handleChatMessage = null;   // 페이지별 새 메시지 처리 (목록/대화방에서 등록)
  let handleChatRead = null;      // 상대가 읽었을 때 처리 (대화방에서 등록)
  let handleChatMessageUpdated = null;   // 상대가 메시지를 수정·삭제했을 때 (대화방에서 등록)
  let handleResync = null;        // 소켓이 다시 열렸을 때 화면을 서버 상태로 맞추는 처리 (페이지별 등록)
  let hasConnectedBefore = false; // 최초 연결과 재연결을 구분한다
  let lastServerContact = 0;      // 서버에서 마지막으로 뭔가 받은 시각

  /*
   * 서버는 30초마다 하트비트를 보낸다.
   * 한동안 아무것도 오지 않으면 연결이 실제로는 죽은 것이므로 직접 닫는다.
   * 닫아야 onclose 가 불려 재연결이 시작되고, 그 사이 폴링도 다시 돈다.
   * (브라우저가 연결을 살아 있다고 잘못 믿는 동안에는 폴링도 멈춰 있다)
   */
  const SERVER_SILENCE_LIMIT_MS = 100000;

  setInterval(() => {
    if (!socketOpen() || lastServerContact === 0) return;
    if (Date.now() - lastServerContact > SERVER_SILENCE_LIMIT_MS) {
      socket.close();
    }
  }, 30000);

  function socketOpen() {
    return socket && socket.readyState === WebSocket.OPEN;
  }

  function connectSocket() {
    if (!badge) return;
    const protocol = location.protocol === 'https:' ? 'wss://' : 'ws://';
    try {
      socket = new WebSocket(protocol + location.host + '/ws');
    } catch (e) {
      return;
    }

    socket.onopen = () => {
      // 최초 연결 때는 페이지 로드가 이미 최신 데이터를 가져왔으므로 건너뛴다.
      // 재연결이라면 끊겨 있던 동안의 변경(수정·삭제·읽음)을 놓쳤을 수 있어 따라잡는다.
      if (hasConnectedBefore) {
        loadBadge();
        // 알림 배지는 notification.js 담당이라 문서 이벤트로 알린다
        document.dispatchEvent(new Event('socket-reconnected'));
        if (handleResync) handleResync();
      }
      hasConnectedBefore = true;
      lastServerContact = Date.now();
    };

    socket.onmessage = (event) => {
      let data;
      try {
        data = JSON.parse(event.data);
      } catch (e) {
        return;
      }
      lastServerContact = Date.now();

      // 하트비트: 서버가 살아 있는지 확인하는 신호이므로 바로 답한다
      if (data.type === 'ping') {
        try { socket.send('{"type":"pong"}'); } catch (e) { /* 곧 끊길 소켓이다 */ }
        return;
      }

      if (data.type === 'chat-badge') {
        loadBadge();   // 신호만 온다. 숫자는 DM 앱에 묻는다
      } else if (data.type === 'chat-message' && handleChatMessage) {
        handleChatMessage(data.message);
      } else if (data.type === 'chat-read' && handleChatRead) {
        handleChatRead(data.roomId, data.messageIds);
      } else if (data.type === 'chat-message-updated' && handleChatMessageUpdated) {
        handleChatMessageUpdated(data.message);
      } else if (data.type === 'noti-badge') {
        // 알림 배지는 notification.js 담당이라 문서 이벤트로 넘긴다
        document.dispatchEvent(new CustomEvent('noti-badge', { detail: { count: data.count || 0 } }));
      }
    };

    // 끊기면 잠시 후 다시 연결한다 (그 동안은 폴링이 메꾼다)
    socket.onclose = () => {
      socket = null;
      setTimeout(connectSocket, 3000);
    };
  }

  if (badge) {
    loadBadge();
    connectSocket();
  }

  // 이 스크립트는 헤더에서 로드되므로, 본문에 있는 요소들은 DOM이 다 그려진 뒤에 찾는다
  document.addEventListener('DOMContentLoaded', initPage);

  function initPage() {

  const roomList = document.getElementById('chatRoomList');

  async function loadRooms() {
    try {
      const res = await dmFetch('/api/chats');
      if (!res.ok) throw new Error();
      const data = await res.json();
      renderRooms(data.rooms || []);
    } catch (e) {
      roomList.innerHTML = '<div class="chat-empty">목록을 불러오지 못했습니다.</div>';
    }
  }

  /**
   * 목록 미리보기 문구.
   * 삭제된 메시지는 내용이 비어 있어 "대화 없음"과 구분되지 않으므로 플래그로 판단한다.
   */
  function previewText(r) {
    if (r.lastMessageDeleted) return '삭제된 메시지입니다.';
    if (r.lastMessage) return escapeHtml(r.lastMessage);
    return '대화를 시작해보세요';
  }

  function renderRooms(rooms) {
    if (rooms.length === 0) {
      roomList.innerHTML = '<div class="chat-empty">아직 대화가 없습니다.<br>프로필에서 메시지 버튼을 눌러 대화를 시작해보세요.</div>';
      return;
    }
    roomList.innerHTML = rooms.map(r => `
      <a class="chat-room-item" href="/chat/${r.roomId}">
        <img class="chat-avatar" src="${r.partnerProfileImageUrl || '/images/default-profile.svg'}" alt="프로필" />
        <div class="chat-room-info">
          <div class="chat-room-top">
            <span class="chat-room-name">${escapeHtml(r.partnerUsername)}</span>
            <span class="chat-room-time">${timeAgo(r.lastMessageAt)}</span>
          </div>
          <div class="chat-room-bottom">
            <span class="chat-room-preview ${r.unreadCount > 0 ? 'unread' : ''}">${previewText(r)}</span>
            ${r.unreadCount > 0 ? `<span class="chat-room-unread">${r.unreadCount > 99 ? '99+' : r.unreadCount}</span>` : ''}
          </div>
        </div>
      </a>
    `).join('');
  }

  if (roomList) {
    loadRooms();
    handleChatMessage = () => loadRooms();   // 새 메시지가 오면 목록을 다시 그린다
    handleResync = () => loadRooms();        // 재연결 시에도 목록을 다시 맞춘다
  }

  const messagesEl = document.getElementById('chatMessages');
  if (!messagesEl) return;

  const roomId = document.getElementById('chatRoomId').value;
  const myId = Number(document.getElementById('chatMyId').value);
  const loadPrevBtn = document.getElementById('chatLoadPrev');
  const form = document.getElementById('chatSendForm');
  const input = document.getElementById('chatInput');
  const sendBtn = document.getElementById('chatSendBtn');

  let oldest = null;       // 화면 맨 위(가장 오래된) 메시지. "이전 메시지 보기"는 이것보다 먼저 보낸 것부터 받는다
  let hasPrev = false;     // 이전 묶음이 더 있는지
  let lastMessageId = 0;   // 폴링 보완용: 마지막으로 그린 메시지 id

  // 화면에 그려둔 메시지의 상태 스냅샷 (id -> 내용과 플래그).
  // 폴링으로 받아온 것과 비교해 "실제로 바뀐 것만" 다시 그리기 위해 둔다.
  const rendered = new Map();

  function remember(m) {
    rendered.set(m.id, { content: m.content, read: m.read, edited: m.edited, deleted: m.deleted });
  }

  function isChanged(prev, m) {
    return prev.content !== m.content || prev.read !== m.read
        || prev.edited !== m.edited || prev.deleted !== m.deleted;
  }

  function messageHtml(m) {
    const mine = m.senderId === myId;
    // 삭제된 메시지는 읽음 체크를 보여줄 이유가 없다
    const readMark = (mine && !m.deleted) ? readCheckHtml(m.read) : '';
    const bubble = m.deleted
      ? `<div class="chat-bubble deleted">삭제된 메시지입니다.</div>`
      : `<div class="chat-bubble">${escapeHtml(m.content)}</div>`;
    // 수정 표시는 말풍선 안이 아니라 시간 뒤에 붙인다 (예: 오후 12:21 (수정됨))
    const editedMark = (m.edited && !m.deleted) ? ' (수정됨)' : '';
    return `
      <div class="chat-msg ${mine ? 'mine' : 'theirs'}" data-id="${m.id}"
           data-created-at="${m.createdAt}" data-read="${m.read}" data-deleted="${m.deleted}">
        ${bubble}
        ${readMark}
        <span class="chat-msg-time">${timeShort(m.createdAt)}${editedMark}</span>
      </div>`;
  }

  /** 이미 그려진 메시지를 새 내용으로 갈아끼운다 (수정·삭제 반영) */
  function replaceMessage(m) {
    const el = messagesEl.querySelector(`.chat-msg[data-id="${m.id}"]`);
    if (!el) return;
    el.outerHTML = messageHtml(m);
    remember(m);
  }

  function scrollToBottom() {
    messagesEl.scrollTop = messagesEl.scrollHeight;
  }

  // 이전 페이지를 붙이거나 새 메시지가 끼어들면 경계가 옮겨 가므로, 매번 지우고 화면의 메시지 전체로 다시 넣는다
  function syncDaySeparators() {
    messagesEl.querySelectorAll('.chat-day').forEach(el => el.remove());
    const messages = messagesEl.querySelectorAll('.chat-msg');
    const now = new Date();
    chatDays.dayStarts(Array.from(messages, el => el.dataset.createdAt)).forEach(i => {
      const label = chatDays.dayLabel(messages[i].dataset.createdAt, now);
      messages[i].insertAdjacentHTML('beforebegin', `<div class="chat-day">${label}</div>`);
    });
  }

  // 맨 뒤에 붙이지 않고 보낸 순서의 자리에 넣는다. 자정 근처에서 내 전송 응답과 상대 푸시가
  // 뒤바뀌어 도착하면 날짜가 섞여 구분선이 두 번 생긴다
  function insertMessage(m) {
    const later = Array.from(messagesEl.querySelectorAll('.chat-msg')).find(el =>
      chatDays.compareSent({ createdAt: el.dataset.createdAt, id: Number(el.dataset.id) }, m) > 0);
    if (later) later.insertAdjacentHTML('beforebegin', messageHtml(m));
    else messagesEl.insertAdjacentHTML('beforeend', messageHtml(m));
    remember(m);
    lastMessageId = Math.max(lastMessageId, m.id);
  }

  function appendMessages(list) {
    if (list.length === 0) return;
    const nearBottom = messagesEl.scrollHeight - messagesEl.scrollTop - messagesEl.clientHeight < 80;
    list.forEach(insertMessage);
    syncDaySeparators();
    if (nearBottom) scrollToBottom();
  }

  // before가 없으면 최신 묶음, 있으면 그 메시지보다 먼저 보낸 것부터 받는다.
  // 페이지 번호로 받으면 방을 연 뒤 오간 메시지만큼 밀려서 이미 보이는 메시지가 다시 붙는다.
  async function fetchMessages(before) {
    const cursor = before
      ? `?beforeAt=${encodeURIComponent(before.createdAt)}&beforeId=${before.id}`
      : '';
    const res = await dmFetch(`/api/chats/${roomId}/messages${cursor}`);
    if (!res.ok) throw new Error();
    return res.json();
  }

  async function markRead() {
    try {
      await dmFetch(`/api/chats/${roomId}/read`, { method: 'POST' });
      loadBadge();
    } catch (e) { /* 읽음 처리는 실패해도 조용히 넘어간다 */ }
  }

  // 볼 수 없는 방이면 목록으로 보낸다. 그 밖의 실패는 상대 정보만 비워 두고 대화는 계속 쓰게 한다
  async function loadPartner() {
    try {
      const res = await dmFetch(`/api/chats/${roomId}`);
      if (res.status === 403 || res.status === 404) {
        location.replace('/chat');
        return;
      }
      if (!res.ok) return;
      const partner = await res.json();
      const link = document.getElementById('chatPartner');
      link.href = '/profile/' + partner.partnerId;
      link.querySelector('.chat-avatar').src = partner.partnerProfileImageUrl || '/images/default-profile.svg';
      link.querySelector('.chat-partner-name').textContent = partner.partnerUsername;
      link.style.visibility = '';
    } catch (e) { /* 상대 정보가 없어도 대화는 할 수 있다 */ }
  }

  // 상대가 읽으면 내 메시지의 읽음 체크를 켠다. 내 메시지가 전부 읽힌 것은 아닐 수 있어 받은 id만 켠다
  handleChatRead = (rid, messageIds) => {
    if (String(rid) !== String(roomId)) return;
    messageIds.forEach(id => {
      const msg = messagesEl.querySelector(`.chat-msg.mine[data-id="${id}"]`);
      if (!msg) return;
      // 읽힌 뒤에는 수정·삭제가 불가능하므로 메뉴 판단용 상태도 같이 갱신한다
      msg.dataset.read = 'true';
      const check = msg.querySelector('.chat-read-check:not(.on)');
      if (!check) return;
      check.outerHTML = readCheckHtml(true);
      // 지금 읽힌 것에만 빛이 퍼진다. 방을 열 때 이미 읽힌 것에는 붙이지 않는다
      msg.querySelector('.chat-read-check').classList.add('lit');
    });
    closeMenu();
  };

  // 상대가 자기 메시지를 수정하거나 삭제하면 내 화면도 갱신한다
  handleChatMessageUpdated = (m) => {
    if (!m || String(m.roomId) !== String(roomId)) return;
    replaceMessage(m);
  };

  // WebSocket 푸시: 이 방의 상대 메시지면 바로 붙이고 읽음 처리한다
  handleChatMessage = (m) => {
    if (!m || String(m.roomId) !== String(roomId)) return;
    if (m.senderId === myId) return;   // 내 메시지는 전송 응답에서 이미 그렸다
    appendMessages([m]);
    markRead();
  };

  // 첫 로드: 최신 묶음을 시간순으로 그린다 (API는 최신순이라 뒤집는다)
  async function initMessages() {
    try {
      const data = await fetchMessages(null);
      const asc = data.messages.slice().reverse();
      loadPrevBtn.insertAdjacentHTML('afterend', asc.map(messageHtml).join(''));
      asc.forEach(remember);
      if (asc.length > 0) oldest = asc[0];
      hasPrev = data.hasNext;
      loadPrevBtn.style.display = hasPrev ? 'block' : 'none';
      if (asc.length > 0) lastMessageId = asc[asc.length - 1].id;
      syncDaySeparators();
      scrollToBottom();
      markRead();
    } catch (e) {
      messagesEl.innerHTML = '<div class="chat-empty">메시지를 불러오지 못했습니다.</div>';
    }
  }

  // 위의 "이전 메시지 보기": 맨 위 메시지보다 먼저 보낸 묶음을 위쪽에 붙인다
  loadPrevBtn.addEventListener('click', async () => {
    try {
      const data = await fetchMessages(oldest);
      const asc = data.messages.slice().reverse();
      if (asc.length > 0) oldest = asc[0];
      const prevHeight = messagesEl.scrollHeight;
      loadPrevBtn.insertAdjacentHTML('afterend', asc.map(messageHtml).join(''));
      asc.forEach(remember);
      hasPrev = data.hasNext;
      loadPrevBtn.style.display = hasPrev ? 'block' : 'none';
      syncDaySeparators();
      // 붙인 만큼 스크롤을 보정해서 보던 위치를 유지한다
      messagesEl.scrollTop = messagesEl.scrollHeight - prevHeight;
    } catch (e) { /* 실패 시 버튼을 다시 누르면 된다 */ }
  });

  /**
   * 서버 상태와 화면을 맞춘다.
   * 새 메시지는 붙이고, 이미 그려둔 메시지는 내용·플래그가 바뀐 것만 다시 그린다.
   * 수정·삭제·읽음은 id가 바뀌지 않으므로 "새 id만 붙이는" 방식으로는 잡히지 않는다.
   */
  async function resyncMessages() {
    try {
      const data = await fetchMessages(null);
      const asc = data.messages.slice().reverse();

      const fresh = [];
      for (const m of asc) {
        const prev = rendered.get(m.id);
        if (!prev) {
          fresh.push(m);
        } else if (isChanged(prev, m)) {
          replaceMessage(m);
        }
      }

      if (fresh.length > 0) {
        appendMessages(fresh);
        if (fresh.some(m => m.senderId !== myId)) markRead();
      }
    } catch (e) { /* 다음 기회에 다시 맞춘다 */ }
  }

  // 소켓이 끊겨 있는 동안에만 폴링으로 대신 맞춘다
  async function pollNew() {
    if (socketOpen()) return;
    await resyncMessages();
  }

  // 재연결 시에도 끊긴 동안의 변경을 따라잡는다
  handleResync = resyncMessages;

  const menu = document.getElementById('chatMsgMenu');
  const editModal = document.getElementById('chatEditModal');
  const editInput = document.getElementById('chatEditInput');
  let targetId = null;   // 메뉴가 열린 대상 메시지 id

  // 여닫기는 dropdown.js가 맡는다. 다른 드롭다운이 열리거나 바깥을 누르면 닫히고, 닫히면 대상도 비운다
  function closeMenu() {
    dropdown.close(menu);
  }

  /** 상대가 읽기 전인 내 메시지에서만 메뉴를 연다 */
  messagesEl.addEventListener('contextmenu', (e) => {
    const el = e.target.closest('.chat-msg.mine');
    if (!el) return;                                   // 상대 메시지는 브라우저 기본 메뉴를 둔다
    if (el.dataset.read === 'true' || el.dataset.deleted === 'true') return;

    e.preventDefault();
    dropdown.open(menu, { onClose: () => { targetId = null; } });
    targetId = el.dataset.id;

    // 메뉴는 .chat-room-container 기준으로 배치되므로(offsetParent),
    // 좌표 변환과 경계 보정 모두 같은 기준을 써야 한다.
    const box = menu.offsetParent.getBoundingClientRect();
    const x = Math.min(e.clientX - box.left, box.width - menu.offsetWidth - 8);
    const y = Math.min(e.clientY - box.top, box.height - menu.offsetHeight - 8);
    menu.style.left = Math.max(8, x) + 'px';
    menu.style.top = Math.max(8, y) + 'px';
  });

  messagesEl.addEventListener('scroll', closeMenu);

  document.getElementById('chatEditBtn').addEventListener('click', () => {
    const el = messagesEl.querySelector(`.chat-msg[data-id="${targetId}"] .chat-bubble`);
    if (!el) return;
    editInput.value = el.textContent;   // 수정 표시가 말풍선 밖으로 빠져서 그대로 쓰면 된다
    editModal.dataset.messageId = targetId;
    editModal.style.display = 'flex';
    closeMenu();
    editInput.focus();
  });

  document.getElementById('chatDeleteBtn').addEventListener('click', async () => {
    const id = targetId;
    closeMenu();
    if (!id) return;
    if (!(await confirmDialog('이 메시지를 삭제할까요?'))) return;
    try {
      const res = await dmFetch(`/api/chats/messages/${id}`, { method: 'DELETE' });
      const data = await res.json();
      if (!res.ok) { showToast(data.message || '삭제하지 못했습니다.', 'error'); return; }
      replaceMessage(data);
    } catch (e) {
      showToast('삭제하지 못했습니다.', 'error');
    }
  });

  document.getElementById('chatEditCancel').addEventListener('click', () => {
    editModal.style.display = 'none';
  });

  document.getElementById('chatEditSave').addEventListener('click', async () => {
    const id = editModal.dataset.messageId;
    const content = editInput.value.trim();
    if (!content) { showToast('메시지 내용을 입력해주세요.', 'error'); return; }
    try {
      const res = await dmFetch(`/api/chats/messages/${id}`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ content })
      });
      const data = await res.json();
      if (!res.ok) { showToast(data.message || '수정하지 못했습니다.', 'error'); return; }
      replaceMessage(data);
      editModal.style.display = 'none';
    } catch (e) {
      showToast('수정하지 못했습니다.', 'error');
    }
  });

  // 전송
  input.addEventListener('input', () => {
    sendBtn.disabled = input.value.trim().length === 0;
  });

  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    const content = input.value.trim();
    if (!content) return;
    sendBtn.disabled = true;
    try {
      const res = await dmFetch(`/api/chats/${roomId}/messages`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ content })
      });
      const data = await res.json();
      if (!res.ok) {
        showToast(data.message || '메시지를 보내지 못했습니다.', 'error');
        return;
      }
      insertMessage(data);
      syncDaySeparators();
      input.value = '';
      scrollToBottom();
      sendLight(input, messagesEl.querySelector(`.chat-msg[data-id="${data.id}"]`));
    } catch (err) {
      showToast('메시지를 보내지 못했습니다.', 'error');
    } finally {
      sendBtn.disabled = input.value.trim().length === 0;
      input.focus();
    }
  });

  loadPartner();
  initMessages();
  setInterval(pollNew, 3000);
  }
})();
