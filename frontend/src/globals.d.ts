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
    bind(button: HTMLElement, panel: HTMLElement): void;
    close(panel: HTMLElement): void;
  };
  toastAfterReload(message: string): void;
  confirmDialog(message: string, options: { okText: string; cancelText: string }): Promise<boolean>;
}
