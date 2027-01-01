(function () {
  const btn = document.getElementById('notiBtn');
  const panel = document.getElementById('notiDropdown');
  const badge = document.getElementById('notiBadge');
  const list = document.getElementById('notiList');
  if (!btn || !panel || !list) return;   // 비로그인 상태에는 알림 영역이 없다

  const unread = createBadge(showBadgeIn(badge), '/api/notifications/unread-count');

  // 목록을 보여줬으면 true(빈 목록 포함). 못 불러왔으면 false
  async function loadNotifications() {
    list.innerHTML = '<div class="noti-empty">불러오는 중…</div>';
    try {
      const res = await fetch('/api/notifications', { credentials: 'include' });
      const data = await res.json();

      if (!res.ok) {
        list.innerHTML = '<div class="noti-empty">알림을 불러오지 못했습니다.</div>';
        return false;
      }

      const items = data.notifications || [];
      if (items.length === 0) {
        list.innerHTML = '<div class="noti-empty">아직 받은 알림이 없습니다.</div>';
        return true;
      }

      list.innerHTML = '';
      items.forEach(n => list.appendChild(buildRow(n)));
      return true;
    } catch (e) {
      console.error(e);
      list.innerHTML = '<div class="noti-empty">알림을 불러오지 못했습니다.</div>';
      return false;
    }
  }

  function buildRow(n) {
    const row = document.createElement('div');
    row.className = 'noti-row' + (n.read ? '' : ' unread');

    const avatar = document.createElement('img');
    avatar.className = 'noti-avatar';
    avatar.src = n.actorProfileImageUrl || '/images/default-profile.svg';
    avatar.alt = '프로필';

    const body = document.createElement('div');
    body.className = 'noti-body';

    const text = document.createElement('div');
    text.className = 'noti-text';
    const who = document.createElement('b');
    who.textContent = n.actorUsername;
    text.appendChild(who);
    text.appendChild(document.createTextNode(' ' + n.message));

    body.appendChild(text);

    // 댓글 알림이면 어떤 댓글인지 미리 보여준다
    if (n.commentContent) {
      const preview = document.createElement('div');
      preview.className = 'noti-preview';
      preview.textContent = n.commentContent;
      body.appendChild(preview);
    }

    const time = document.createElement('div');
    time.className = 'noti-time';
    time.textContent = timeAgo(n.createdAt);
    body.appendChild(time);

    row.appendChild(avatar);
    row.appendChild(body);

    // 게시글 알림이면 썸네일을 함께 보여준다
    if (n.postImageUrl) {
      const thumb = document.createElement('img');
      thumb.className = 'noti-thumb';
      thumb.src = n.postImageUrl;
      thumb.alt = '게시글';
      row.appendChild(thumb);
    }

    row.addEventListener('click', () => {
      dropdown.close(panel);
      if (n.type === 'FOLLOW') {
        window.location.href = '/profile/' + n.actorId;
      } else if (n.postId) {
        window.location.href = '/#post-' + n.postId;   // 메인에서 해당 게시글 모달이 열린다
      }
    });

    return row;
  }

  // 여닫기와 바깥 클릭은 dropdown.js가 맡는다. 여기서는 열 때 할 일만 정한다
  dropdown.bind(btn, panel, {
    onOpen: async () => {
      if (!await loadNotifications()) return;   // 보지 못한 알림은 읽음으로 바꾸지 않는다

      // 열어서 확인했으므로 읽음 처리하고 배지를 지운다
      try {
        const res = await fetch('/api/notifications/read', { method: 'POST', credentials: 'include' });
        if (res.ok) unread.set(0);   // 읽음 처리가 안 됐으면 배지를 남긴다
      } catch (err) { /* 무시 */ }
    }
  });

  // 웹소켓 푸시(chat.js가 전달)로 배지를 실시간 갱신한다
  document.addEventListener('noti-badge', (e) => {
    unread.set(e.detail.count);
  });
  // 끊겨 있는 동안 놓친 숫자를 맞춘다
  document.addEventListener('socket-reconnected', unread.load);

  unread.load();
})();
