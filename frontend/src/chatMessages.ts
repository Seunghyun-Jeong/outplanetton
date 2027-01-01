// 대화방의 메시지 상태. DOM을 쓰지 않는다
export interface ChatState {
  /** 보낸 순서 */
  messages: ChatMessage[];
  hasPrev: boolean;
  loadFailed: boolean;
  /** 화면을 보는 동안 읽힌 것. 여기 있는 것만 읽음 표시에 빛이 퍼진다 */
  lit: number[];
}

export type ChatAction =
  /** 첫 페이지와 이전 페이지 */
  | { type: 'page'; messages: ChatMessage[]; hasPrev: boolean }
  /** 전송 응답, 푸시, 폴링 */
  | { type: 'merge'; messages: ChatMessage[] }
  /** 수정, 삭제. 화면에 있는 것만 바꾼다 */
  | { type: 'replace'; message: ChatMessage }
  | { type: 'read'; ids: number[]; myId: number }
  | { type: 'loadFailed' };

export const initialChat: ChatState = { messages: [], hasPrev: false, loadFailed: false, lit: [] };

/** 어느 경로로 왔든 id로 합쳐, 폴링이 전송 응답보다 먼저 가져온 메시지도 한 번만 보인다 */
function merge(current: ChatMessage[], incoming: ChatMessage[]) {
  const byId = new Map(current.map((message) => [message.id, message]));
  for (const message of incoming) {
    // 서버에서 읽음이 풀리는 일은 없다. 늦게 온 응답이 읽음 표시를 끄지 않게 한다
    byId.set(message.id, { ...message, read: message.read || !!byId.get(message.id)?.read });
  }
  return [...byId.values()].sort(window.chatDays.compareSent);
}

export function chatReducer(state: ChatState, action: ChatAction): ChatState {
  switch (action.type) {
    case 'page':
      return { ...state, messages: merge(state.messages, action.messages), hasPrev: action.hasPrev };
    case 'merge':
      return { ...state, messages: merge(state.messages, action.messages) };
    case 'replace':
      return state.messages.some((message) => message.id === action.message.id)
        ? { ...state, messages: merge(state.messages, [action.message]) }
        : state;
    case 'read': {
      const newly = state.messages
        .filter((message) => message.senderId === action.myId && !message.read && action.ids.includes(message.id))
        .map((message) => message.id);
      return {
        ...state,
        messages: state.messages.map((message) => (newly.includes(message.id) ? { ...message, read: true } : message)),
        lit: [...state.lit, ...newly],
      };
    }
    case 'loadFailed':
      return { ...state, loadFailed: true };
  }
}
