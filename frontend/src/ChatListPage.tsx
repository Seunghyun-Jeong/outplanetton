import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect } from 'react';
import { Link, useLocation } from 'react-router';
import { api } from './api';
import { usePush } from './PushProvider';
import { ROUTES } from './routes';

interface ChatRoom {
  roomId: number;
  partnerUsername: string;
  partnerProfileImageUrl: string | null;
  lastMessage: string | null;
  lastMessageDeleted: boolean;
  lastMessageAt: string;
  unreadCount: number;
}

export function ChatListPage() {
  const { key } = useLocation();
  const client = useQueryClient();
  const { subscribe } = usePush();
  // 들어올 때마다 새 조회다. 옛 캐시의 안 읽은 수가 잠깐 보이지 않게 한다
  const rooms = useQuery({
    queryKey: ['chat-rooms', key],
    queryFn: () => api<{ rooms: ChatRoom[] }>('/api/chats', undefined, window.dmFetch),
    gcTime: 0,
  });

  useEffect(() => {
    function reload() {
      // 취소하지 않으면 처음 받는 중에 온 신호는 그 조회에 합쳐져 새 메시지를 놓친다
      client.cancelQueries({ queryKey: ['chat-rooms', key] });
      client.refetchQueries({ queryKey: ['chat-rooms', key] });
    }
    return subscribe({
      onMessage(data) {
        if (data.type === 'chat-message') reload();
      },
      onReconnect: reload,
    });
  }, [client, key, subscribe]);

  function list() {
    if (rooms.isError) return <div className="chat-empty">목록을 불러오지 못했습니다.</div>;
    if (rooms.isPending) return <div className="chat-empty">불러오는 중…</div>;
    if (rooms.data.rooms.length === 0) {
      return (
        <div className="chat-empty">아직 대화가 없습니다.<br />프로필에서 메시지 버튼을 눌러 대화를 시작해보세요.</div>
      );
    }
    return rooms.data.rooms.map((room) => (
      <Link key={room.roomId} className="chat-room-item" to={`${ROUTES.chat}/${room.roomId}`}>
        <img className="chat-avatar" src={room.partnerProfileImageUrl || '/images/default-profile.svg'} alt="프로필" />
        <div className="chat-room-info">
          <div className="chat-room-top">
            <span className="chat-room-name">{room.partnerUsername}</span>
            <span className="chat-room-time">{window.timeAgo(room.lastMessageAt)}</span>
          </div>
          <div className="chat-room-bottom">
            <span className={room.unreadCount > 0 ? 'chat-room-preview unread' : 'chat-room-preview'}>
              {/* 삭제된 메시지는 내용이 비어 있어 "대화 없음"과 구분되지 않으므로 플래그로 판단한다 */}
              {room.lastMessageDeleted ? '삭제된 메시지입니다.' : room.lastMessage || '대화를 시작해보세요'}
            </span>
            {room.unreadCount > 0 && (
              <span className="chat-room-unread">{room.unreadCount > 99 ? '99+' : room.unreadCount}</span>
            )}
          </div>
        </div>
      </Link>
    ));
  }

  return (
    <div className="chat-container">
      <h2 className="chat-title">메시지</h2>
      <div id="chatRoomList" className="chat-room-list">{list()}</div>
    </div>
  );
}
