import { useMutation } from '@tanstack/react-query';
import { FormEvent, useRef, useState } from 'react';
import { Link } from 'react-router';
import { api, ApiError, errorMessage } from './api';
import { ROUTES } from './routes';

interface Credentials {
  username: string;
  password: string;
  cancelWithdrawal: boolean;
}

export function LoginPage() {
  const username = useRef<HTMLInputElement>(null);
  const password = useRef<HTMLInputElement>(null);
  const [formError, setFormError] = useState('');

  const login = useMutation({
    mutationFn: (credentials: Credentials) => api<{ message: string }>('/api/users/login', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(credentials),
    }),
    onSuccess: (data) => {
      window.toastAfterReload(data.message);
      window.location.assign('/');
    },
  });

  function send(credentials: Credentials) {
    login.mutate(credentials, {
      onError: (error) => {
        if (error instanceof ApiError && error.data.withdrawalPending) {
          window.confirmDialog(error.message, { okText: '탈퇴 취소', cancelText: '닫기' }).then((ok) => {
            // 확인창이 떠 있는 동안 입력란을 고쳐도 처음 입력한 값으로 보낸다
            if (ok) send({ ...credentials, cancelWithdrawal: true });
          });
          return;
        }
        setFormError(errorMessage(error, '로그인에 실패했습니다.', '서버 오류로 로그인에 실패했습니다.'));
      },
    });
  }

  function submit(event: FormEvent) {
    event.preventDefault();
    setFormError('');

    const inputs = [username.current!, password.current!];
    const empty = inputs.find((input) => !input.value);
    if (empty) {
      setFormError('아이디와 비밀번호를 모두 입력해주세요.');
      empty.focus();
      return;
    }
    send({ username: inputs[0].value, password: inputs[1].value, cancelWithdrawal: false });
  }

  return (
    <main className="auth">
      <h2>로그인</h2>

      <form id="loginForm" className="auth-form" onSubmit={submit}>
        {/* 아이디 입력란은 휴대폰 자판이 첫 글자를 대문자로 바꾸지 않게 한다. 가입 규칙이 소문자만 받는다 */}
        <label htmlFor="username">아이디</label>
        <input type="text" name="username" id="username" autoComplete="username" autoCapitalize="none"
          spellCheck={false} ref={username} />

        <label htmlFor="password">비밀번호</label>
        <input type="password" name="password" id="password" autoComplete="current-password" ref={password} />

        {/* 어느 입력란이 틀렸는지 알려 주는 것처럼 보이지 않게, 로그인 오류는 모두 여기에 보인다 */}
        <p className="form-error" aria-live="polite">{formError}</p>
        <button type="submit" disabled={login.isPending || login.isSuccess}>로그인</button>
      </form>

      <p className="auth-switch">계정이 없나요? <Link to={ROUTES.signup}>회원가입</Link></p>
    </main>
  );
}
