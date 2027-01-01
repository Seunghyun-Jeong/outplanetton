import { useMutation } from '@tanstack/react-query';
import { api, rulesStatusText, useMe, useSignUpRules } from './api';
import { newPasswordError, PasswordFields } from './PasswordFields';
import { useFieldForm } from './useFieldForm';

const FIELDS = ['currentPassword', 'newPassword', 'newPasswordConfirm'] as const;

export function PasswordPage() {
  const me = useMe().data!;
  const rules = useSignUpRules();
  const rulesStatus = rulesStatusText('비밀번호 규칙', rules.isError);
  const conditions = rules.data?.passwordConditions;

  const form = useFieldForm(FIELDS, (field, value) => {
    if (field === 'currentPassword') return value(field) ? null : '현재 비밀번호를 입력해주세요.';
    if (field === 'newPassword') return newPasswordError(value(field), conditions);
    return window.authForm.confirmError(value('newPassword'), value(field));
  });

  const change = useMutation({
    mutationFn: (body: { currentPassword: string; newPassword: string }) =>
      api<{ message: string }>('/api/users/password', {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(body),
      }),
    onSuccess: (data) => {
      window.toastAfterReload(data.message);
      window.location.assign(`/profile/${me.id}`);
    },
    onError: (error) => form.showServerError(error, ['currentPassword', 'newPassword'],
      '비밀번호 변경에 실패했습니다.', '서버 오류로 비밀번호 변경에 실패했습니다.'),
  });

  const submit = form.submit(rules.data ? null : rulesStatus,
    () => change.mutate({ currentPassword: form.value('currentPassword'), newPassword: form.value('newPassword') }));

  return (
    <main className="auth">
      <h2>비밀번호 변경</h2>

      <form id="passwordForm" className="auth-form" onSubmit={submit}>
        <label htmlFor="currentPassword">현재 비밀번호</label>
        <input type="password" autoComplete="current-password" {...form.input('currentPassword')} />
        <div className="field-msg one-line" id="currentPasswordMsg">
          <p className="field-error" aria-live="polite">{form.errors.currentPassword}</p>
        </div>

        <PasswordFields form={form} field="newPassword" label="새 비밀번호" confirmField="newPasswordConfirm"
          confirmLabel="새 비밀번호 확인" conditions={conditions} rulesStatus={rulesStatus} />

        <p className="form-error" aria-live="polite">{form.formError}</p>
        <button type="submit" disabled={change.isPending || change.isSuccess}>변경하기</button>
      </form>
    </main>
  );
}
