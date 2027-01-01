import { createContext, type ReactNode, useContext, useEffect, useRef, useState } from 'react';
import { useMe } from './api';

interface PushHandlers {
  onMessage(data: PushData): void;
  onReconnect(): void;
}

interface Push {
  /** 해제 함수를 돌려준다 */
  subscribe(handlers: PushHandlers): () => void;
  isOpen(): boolean;
  /** 대화방이 읽음 처리한 뒤에도 불러야 해서 DM 배지는 헤더가 아니라 여기서 센다 */
  reloadChatBadge(): Promise<void>;
}

const PushContext = createContext<(Push & { chatLabel: string }) | null>(null);

export const usePush = () => useContext(PushContext)!;

/** 헤더와 화면이 소켓 하나를 같이 쓴다. 화면을 옮겨도 남아 다시 연결하지 않는다 */
export function PushProvider({ children }: { children: ReactNode }) {
  const loggedIn = !!useMe().data;
  const [chatLabel, setChatLabel] = useState('');
  const socket = useRef<ReturnType<typeof window.connectPushSocket>>(null);
  // 자식의 effect가 먼저 실행되므로 구독은 소켓과 따로 받아 둔다
  const [subscribers] = useState(() => new Set<PushHandlers>());
  const [push] = useState<Push>(() => {
    const badge = window.createBadge(setChatLabel, '/api/chats/unread-count', window.dmFetch);
    return {
      subscribe(handlers) {
        subscribers.add(handlers);
        return () => {
          subscribers.delete(handlers);
        };
      },
      isOpen: () => socket.current?.isOpen() ?? false,
      reloadChatBadge: window.coalesceCalls(badge.load),
    };
  });

  useEffect(() => {
    if (!loggedIn) return;
    push.reloadChatBadge();
    const connected = window.connectPushSocket({
      onMessage(data) {
        if (data.type === 'chat-badge') push.reloadChatBadge(); // 신호만 온다. 숫자는 DM 앱에 묻는다
        subscribers.forEach((handlers) => handlers.onMessage(data));
      },
      onReconnect() {
        push.reloadChatBadge();
        subscribers.forEach((handlers) => handlers.onReconnect());
      },
    });
    socket.current = connected;
    return () => {
      connected.close();
      socket.current = null;
    };
  }, [loggedIn, push, subscribers]);

  return <PushContext value={{ ...push, chatLabel }}>{children}</PushContext>;
}
