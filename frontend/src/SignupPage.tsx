import { useMutation } from '@tanstack/react-query';
import { Link } from 'react-router';
import { api, rulesStatusText, useSignUpRules } from './api';
import { newPasswordError, PasswordFields } from './PasswordFields';
import { ROUTES } from './routes';
import { useFieldForm } from './useFieldForm';

const FIELDS = ['username', 'password', 'passwordConfirm'] as const;

export function SignupPage() {
  const rules = useSignUpRules();
  const rulesStatus = rulesStatusText('가입 규칙', rules.isError);
  const conditions = rules.data?.passwordConditions;

  const form = useFieldForm(FIELDS, (field, value) => {
    if (field === 'passwordConfirm') return window.authForm.confirmError(value('password'), value(field));
    if (field === 'password') return newPasswordError(value(field), conditions);
    // 규칙을 받기 전에는 판정하지 않는다
    return rules.data ? window.authForm.usernameError(value(field), rules.data.username) : null;
  });

  const signup = useMutation({
    mutationFn: (body: FormData) => api<{ message: string; redirectUrl: string }>('/api/users/signup', {
      method: 'POST',
      body,
    }),
    onSuccess: (data) => {
      window.toastAfterReload(data.message);
      window.location.assign(data.redirectUrl);
    },
    onError: (error) => form.showServerError(error, ['username', 'password'],
      '회원가입에 실패했습니다.', '서버 오류로 회원가입에 실패했습니다.'),
  });

  const submit = form.submit(rules.data ? null : rulesStatus,
    (element) => signup.mutate(new FormData(element)));

  return (
    <main className="auth">
      <h2>회원가입</h2>

      <form id="signupForm" className="auth-form" onSubmit={submit}>
        {/* 아이디 입력란은 휴대폰 자판이 첫 글자를 대문자로 바꾸지 않게 한다. 가입 규칙이 소문자만 받는다 */}
        <label htmlFor="username">아이디</label>
        <input type="text" name="username" autoComplete="username" autoCapitalize="none" spellCheck={false}
          {...form.input('username')} />
        <div className="field-msg" id="usernameMsg">
          <p className="field-error" aria-live="polite">{form.errors.username}</p>
          <p className="field-hint">{rules.data ? rules.data.username.hint : rulesStatus}</p>
        </div>

        <PasswordFields form={form} field="password" label="비밀번호" confirmField="passwordConfirm"
          confirmLabel="비밀번호 확인" conditions={conditions} rulesStatus={rulesStatus} />

        <p className="form-error" aria-live="polite">{form.formError}</p>
        <button type="submit" disabled={signup.isPending || signup.isSuccess}>가입하기</button>
      </form>

      <p className="auth-switch">이미 계정이 있나요? <Link to={ROUTES.login}>로그인</Link></p>
    </main>
  );
}
