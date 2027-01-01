// 본 앱 static/js의 스크립트(staticScripts.ts)가 window에 붙이는 것
interface ChatMessage {
  id: number;
  roomId: number;
  senderId: number;
  content: string;
  createdAt: string;
  read: boolean;
  edited: boolean;
  deleted: boolean;
}

/** 푸시 WebSocket으로 오는 메시지. 모양은 본 앱의 PushSubscriber와 DM 앱의 ChatService가 정한다 */
type PushData =
  | { type: 'chat-badge' }
  | { type: 'noti-badge'; count: number }
  | { type: 'chat-message'; message: ChatMessage }
  | { type: 'chat-message-updated'; message: ChatMessage }
  | { type: 'chat-read'; roomId: number; messageIds: number[] };

interface UsernameRule {
  min: number;
  max: number;
  regex: string;
  lengthMessage: string;
  patternMessage: string;
}

interface Window {
  authForm: {
    usernameError(value: string, rule: UsernameRule): string | null;
    passwordStates(value: string, regexes: string[]): boolean[];
    confirmError(password: string, confirm: string): string | null;
    conditionState(met: boolean): string;
    splitError<F extends string>(data: { field?: string; message?: string }, fields: F[]):
      { field: F | null; message: string | null };
  };
  dropdown: {
    bind(button: HTMLElement, panel: HTMLElement, options?: { onOpen(): void }): void;
    open(panel: HTMLElement, options?: { onClose(): void }): void;
    close(panel: HTMLElement): void;
  };
  createBadge(display: (label: string) => void, url: string,
    request?: (url: string, init?: RequestInit) => Promise<Response>):
    { load(): Promise<void>; set(count: number): void };
  dmFetch(url: string, init?: RequestInit): Promise<Response>;
  coalesceCalls(task: () => Promise<void>): () => Promise<void>;
  connectPushSocket(handlers: { onMessage(data: PushData): void; onReconnect(): void }):
    { isOpen(): boolean; close(): void };
  chatDays: {
    dayStarts(createdAts: string[]): number[];
    dayLabel(createdAt: string, now: Date): string;
    compareSent(a: { createdAt: string; id: number }, b: { createdAt: string; id: number }): number;
  };
  sendLight(input: HTMLElement, message: HTMLElement): void;
  showToast(message: string, type: 'error'): void;
  account: { logout(): void; withdraw(graceDays: number): Promise<void> };
  timeAgo(iso: string): string;
  toastAfterReload(message: string): void;
  confirmDialog(message: string, options?: { okText: string; cancelText: string }): Promise<boolean>;
}
