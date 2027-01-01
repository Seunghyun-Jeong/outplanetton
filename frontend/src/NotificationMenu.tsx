import { useEffect, useRef, useState } from 'react';
import { api } from './api';

interface Notification {
  id: number;
  type: string;
  actorId: number;
  actorUsername: string;
  actorProfileImageUrl: string | null;
  postId: number | null;
  postImageUrl: string | null;
  commentContent: string | null;
  message: string;
  createdAt: string;
  read: boolean;
}

/** 헤더의 알림 드롭다운. Thymeleaf 화면의 notification.js와 문구, 마크업, 동작을 같게 둔다 */
export function NotificationMenu({ badgeLabel, onRead }: { badgeLabel: string; onRead: () => void }) {
  const button = useRef<HTMLButtonElement>(null);
  const panel = useRef<HTMLDivElement>(null);
  // 문자열은 목록 대신 보일 안내다
  const [items, setItems] = useState<Notification[] | string>([]);

  useEffect(() => {
    // dropdown.js는 버튼마다 처음 한 번만 걸므로, onOpen에서는 렌더마다 바뀌지 않는 것만 쓴다
    window.dropdown.bind(button.current!, panel.current!, {
      onOpen: async () => {
        setItems('불러오는 중…');
        try {
          const data = await api<{ notifications?: Notification[] }>('/api/notifications');
          const list = data.notifications ?? [];
          setItems(list.length ? list : '아직 받은 알림이 없습니다.');
        } catch (error) {
          console.error(error);
          setItems('알림을 불러오지 못했습니다.');
          return; // 보지 못한 알림은 읽음으로 바꾸지 않는다
        }

        try {
          await api('/api/notifications/read', { method: 'POST' });
          onRead();
        } catch {
          // 읽음 처리가 안 됐으면 배지를 남긴다
        }
      },
    });
  }, []);

  function go(notification: Notification) {
    window.dropdown.close(panel.current!);
    if (notification.type === 'FOLLOW') {
      window.location.href = `/profile/${notification.actorId}`;
    } else if (notification.postId) {
      window.location.href = `/#post-${notification.postId}`; // 메인에서 해당 게시글 모달이 열린다
    }
  }

  return (
    <div className="noti-menu">
      <button id="notiBtn" className="noti-btn" aria-label="알림" ref={button}>
        <svg viewBox="0 0 24 24" width="24" height="24" fill="none" stroke="currentColor" strokeWidth="2"
          strokeLinecap="round" strokeLinejoin="round">
          <path d="M18 8A6 6 0 0 0 6 8c0 7-3 9-3 9h18s-3-2-3-9" />
          <path d="M13.73 21a2 2 0 0 1-3.46 0" />
        </svg>
        <span id="notiBadge" className="noti-badge" style={{ display: badgeLabel ? 'flex' : 'none' }}>
          {badgeLabel}
        </span>
      </button>

      <div id="notiDropdown" className="noti-dropdown" style={{ display: 'none' }} ref={panel}>
        <div className="noti-header">알림</div>
        <div id="notiList" className="noti-list">
          {typeof items === 'string' ? <div className="noti-empty">{items}</div> : items.map((item) => (
            <div key={item.id} className={item.read ? 'noti-row' : 'noti-row unread'} onClick={() => go(item)}>
              <img className="noti-avatar" src={item.actorProfileImageUrl || '/images/default-profile.svg'} alt="프로필" />
              <div className="noti-body">
                <div className="noti-text"><b>{item.actorUsername}</b>{` ${item.message}`}</div>
                {item.commentContent && <div className="noti-preview">{item.commentContent}</div>}
                <div className="noti-time">{window.timeAgo(item.createdAt)}</div>
              </div>
              {item.postImageUrl && <img className="noti-thumb" src={item.postImageUrl} alt="게시글" />}
            </div>
          ))}
        </div>
      </div>
    </div>
  );
}
