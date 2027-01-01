import { useMutation } from '@tanstack/react-query';
import { FormEvent, useRef, useState } from 'react';
import { Link } from 'react-router';
import { api, ApiError, errorMessage, useSignUpRules } from './api';
import { ROUTES } from './routes';

type Field = 'username' | 'password' | 'passwordConfirm';
// 키가 있으면 오류 상태다. 빈 문구는 안내(비밀번호 조건 목록)를 그대로 두고 입력란만 표시한다
type Errors = Partial<Record<Field, string>>;

const FAIL_MESSAGE = '회원가입에 실패했습니다.';

export function SignupPage() {
  const inputs = {
    username: useRef<HTMLInputElement>(null),
    password: useRef<HTMLInputElement>(null),
    passwordConfirm: useRef<HTMLInputElement>(null),
  };
  const [passwordValue, setPasswordValue] = useState('');
  const [errors, setErrors] = useState<Errors>({});
  const [formError, setFormError] = useState('');
  const rules = useSignUpRules();
  const rulesStatus = rules.isError
    ? '가입 규칙을 불러오지 못했습니다. 새로고침해 주세요.'
    : '가입 규칙을 불러오는 중입니다.';
  const conditions = rules.data?.passwordConditions ?? [];
  const states = window.authForm.passwordStates(passwordValue, conditions.map((condition) => condition.regex));

  const signup = useMutation({
    mutationFn: (form: FormData) => api<{ message: string; redirectUrl: string }>('/api/users/signup', {
      method: 'POST',
      body: form,
    }),
    onSuccess: (data) => {
      window.toastAfterReload(data.message);
      window.location.assign(data.redirectUrl);
    },
    onError: (error) => {
      const { field } = window.authForm.splitError(error instanceof ApiError ? error.data : {},
        ['username', 'password']);
      const message = errorMessage(error, FAIL_MESSAGE, '서버 오류로 회원가입에 실패했습니다.');
      if (field) {
        setErrors({ [field]: message });
        inputs[field].current!.focus();
      } else {
        setFormError(message);
      }
    },
  });

  /** 틀리면 보일 문구, 맞으면 null. 규칙이 필요한 입력란은 규칙을 받기 전에는 판정하지 않는다 */
  function check(field: Field): string | null {
    const value = inputs[field].current!.value;
    if (field === 'passwordConfirm') {
      return window.authForm.confirmError(inputs.password.current!.value, value);
    }
    if (!rules.data) return null;
    if (field === 'username') return window.authForm.usernameError(value, rules.data.username);
    const regexes = rules.data.passwordConditions.map((condition) => condition.regex);
    return window.authForm.passwordStates(value, regexes).every(Boolean) ? null : '';
  }

  // 벗어날 때는 오류를 보이기만 한다. 여기서 지우면 서버가 준 오류(아이디 중복)가 사라진다
  function checkOnBlur(field: Field) {
    const error = check(field);
    if (error !== null) setErrors((previous) => ({ ...previous, [field]: error }));
  }

  function clear(...fields: Field[]) {
    setErrors((previous) => {
      const next = { ...previous };
      fields.forEach((field) => delete next[field]);
      return next;
    });
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!rules.data) {
      setFormError(rulesStatus);
      return;
    }
    setFormError('');
    const found: Errors = {};
    for (const field of Object.keys(inputs) as Field[]) {
      const error = check(field);
      if (error !== null) found[field] = error;
    }
    setErrors(found);
    const first = Object.keys(found)[0] as Field | undefined;
    if (first) {
      inputs[first].current!.focus();
      return;
    }
    signup.mutate(new FormData(event.currentTarget));
  }

  const invalid = (field: Field) => (errors[field] !== undefined ? true : undefined);

  return (
    <main className="auth">
      <h2>회원가입</h2>

      <form id="signupForm" className="auth-form" onSubmit={submit}>
        {/* 아이디 입력란은 휴대폰 자판이 첫 글자를 대문자로 바꾸지 않게 한다. 가입 규칙이 소문자만 받는다 */}
        <label htmlFor="username">아이디</label>
        <input type="text" name="username" id="username" autoComplete="username" autoCapitalize="none"
          spellCheck={false} aria-describedby="usernameMsg" aria-invalid={invalid('username')} ref={inputs.username}
          onInput={() => clear('username')}
          onBlur={(event) => { if (event.target.value) checkOnBlur('username'); }} />
        <div className="field-msg" id="usernameMsg">
          <p className="field-error" aria-live="polite">{errors.username}</p>
          <p className="field-hint">{rules.data ? rules.data.username.hint : rulesStatus}</p>
        </div>

        <label htmlFor="password">비밀번호</label>
        {/* maxlength를 걸지 않는다. 붙여 넣은 비밀번호가 모르는 사이에 잘린다 */}
        <input type="password" id="password" name="password" autoComplete="new-password"
          aria-describedby="passwordMsg" aria-invalid={invalid('password')} ref={inputs.password}
          onInput={(event) => {
            setPasswordValue(event.currentTarget.value);
            clear('password', 'passwordConfirm');
          }}
          onBlur={(event) => {
            if (inputs.passwordConfirm.current!.value) checkOnBlur('passwordConfirm');
            if (event.target.value) checkOnBlur('password');
          }} />
        <div className="field-msg" id="passwordMsg">
          <p className="field-error" aria-live="polite">{errors.password}</p>
          {rules.data ? (
            <ul className="password-rules">
              {conditions.map((condition, i) => (
                <li key={condition.label} className={states[i] ? 'met' : undefined}>
                  <span>{condition.label}</span>{' '}
                  <span className="sr-only">{window.authForm.conditionState(states[i])}</span>
                </li>
              ))}
            </ul>
          ) : <p className="field-hint">{rulesStatus}</p>}
        </div>

        <label htmlFor="passwordConfirm">비밀번호 확인</label>
        <input type="password" id="passwordConfirm" autoComplete="new-password"
          aria-describedby="passwordConfirmMsg" aria-invalid={invalid('passwordConfirm')} ref={inputs.passwordConfirm}
          onInput={() => clear('passwordConfirm')}
          onBlur={(event) => { if (event.target.value) checkOnBlur('passwordConfirm'); }} />
        <div className="field-msg one-line" id="passwordConfirmMsg">
          <p className="field-error" aria-live="polite">{errors.passwordConfirm}</p>
        </div>

        <p className="form-error" aria-live="polite">{formError}</p>
        <button type="submit" disabled={signup.isPending || signup.isSuccess}>가입하기</button>
      </form>

      <p className="auth-switch">이미 계정이 있나요? <Link to={ROUTES.login}>로그인</Link></p>
    </main>
  );
}
