// 본 앱 static/js의 스크립트(staticScripts.ts)가 window에 붙이는 것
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
    close(panel: HTMLElement): void;
  };
  createBadge(display: (label: string) => void, url: string,
    request?: (url: string, init?: RequestInit) => Promise<Response>):
    { load(): Promise<void>; set(count: number): void };
  dmFetch(url: string, init?: RequestInit): Promise<Response>;
  coalesceCalls(task: () => Promise<void>): () => Promise<void>;
  connectPushSocket(handlers: { onMessage(data: { type: string; count?: number }): void; onReconnect(): void }):
    { isOpen(): boolean; close(): void };
  account: { logout(): void; withdraw(graceDays: number): Promise<void> };
  timeAgo(iso: string): string;
  toastAfterReload(message: string): void;
  confirmDialog(message: string, options: { okText: string; cancelText: string }): Promise<boolean>;
}
