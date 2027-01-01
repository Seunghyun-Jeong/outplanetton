// 헤더의 DM 배지와 푸시 WebSocket 연결. DM 화면은 React가 그린다.
(function () {
  'use strict';

  // 배지 요소가 있다 = 로그인 상태다
  const badgeEl = document.getElementById('chatBadge');
  if (!badgeEl) return;

  const badge = createBadge(showBadgeIn(badgeEl), '/api/chats/unread-count', dmFetch);
  const loadBadge = coalesceCalls(badge.load);
  loadBadge();

  connectPushSocket({
    onMessage(data) {
      if (data.type === 'chat-badge') {
        loadBadge();   // 신호만 온다. 숫자는 DM 앱에 묻는다
      } else if (data.type === 'noti-badge') {
        // 알림 배지는 notification.js 담당이라 문서 이벤트로 넘긴다
        document.dispatchEvent(new CustomEvent('noti-badge', { detail: { count: data.count || 0 } }));
      }
    },
    onReconnect() {
      loadBadge();
      // 알림 배지는 notification.js 담당이라 문서 이벤트로 알린다
      document.dispatchEvent(new Event('socket-reconnected'));
    }
  });
})();
