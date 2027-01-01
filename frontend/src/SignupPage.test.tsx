import { screen, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { renderApp } from './testApp';

const SIGNUP = 'POST /api/users/signup';
const RULES = 'GET /api/users/signup-rules';

// 실제 가입 규칙은 서버가 준다. 화면에 적어 둔 값으로 검사하지 않는지 보려고 실제와 다른 값을 쓴다
const rules = {
  username: {
    min: 2, max: 4, regex: '^[a-z]+$', hint: '아이디 안내', lengthMessage: '길이 오류', patternMessage: '문자 오류',
  },
  passwordConditions: [{ label: '3자 이상', regex: '^.{3,}$' }, { label: '숫자', regex: '\\d' }],
};

async function open(replies: Parameters<typeof renderApp>[1] = {}) {
  const app = renderApp('/signup', { [RULES]: [{ body: rules }], ...replies });
  await screen.findByText('아이디 안내');
  return app;
}

const username = () => screen.getByLabelText('아이디');
const password = () => screen.getByLabelText('비밀번호');
const confirm = () => screen.getByLabelText('비밀번호 확인');
const submitButton = () => screen.getByRole<HTMLButtonElement>('button', { name: '가입하기' });
const fieldError = (input: HTMLElement) =>
  document.getElementById(input.getAttribute('aria-describedby')!)!.querySelector('.field-error')!.textContent;
const conditions = () =>
  Array.from(document.querySelectorAll('.password-rules li'), (li) => [li.className, li.textContent]);

async function fillValid(user: ReturnType<typeof renderApp>['user']) {
  await user.type(username(), 'abc');
  await user.type(password(), 'ab1');
  await user.type(confirm(), 'ab1');
}

describe('가입', () => {
  it('비우고 보내면 요청 없이 입력란마다 오류를 보이고 첫 입력란으로 초점을 옮긴다', async () => {
    const { user, sent } = await open();
    await user.click(submitButton());

    expect(fieldError(username())).toBe('길이 오류');
    expect(username().getAttribute('aria-invalid')).toBe('true');
    // 비밀번호는 조건 목록이 안내를 대신해 문구 없이 표시만 한다
    expect(password().getAttribute('aria-invalid')).toBe('true');
    expect(fieldError(password())).toBe('');
    expect(document.activeElement).toBe(username());
    expect(sent(SIGNUP)).toEqual([]);
  });

  it('입력란을 벗어날 때 값이 있으면 검사하고 다시 입력하면 지운다', async () => {
    const { user } = await open();
    await user.click(username());
    await user.tab();
    expect(username().getAttribute('aria-invalid')).toBeNull();

    await user.type(username(), 'AB');
    await user.tab();
    expect(fieldError(username())).toBe('문자 오류');

    await user.type(username(), 'c');
    expect(fieldError(username())).toBe('');
    expect(username().getAttribute('aria-invalid')).toBeNull();
  });

  it('비밀번호를 입력하는 대로 조건의 충족과 미충족을 표시한다', async () => {
    const { user } = await open();
    expect(conditions()).toEqual([['', '3자 이상 미충족'], ['', '숫자 미충족']]);

    await user.type(password(), '1');
    expect(conditions()).toEqual([['', '3자 이상 미충족'], ['met', '숫자 충족']]);

    await user.type(password(), 'ab');
    expect(conditions()).toEqual([['met', '3자 이상 충족'], ['met', '숫자 충족']]);
  });

  it('비밀번호 확인이 다르면 알리고, 비밀번호를 고치면 지웠다가 벗어날 때 다시 본다', async () => {
    const { user, sent } = await open();
    await user.type(username(), 'abc');
    await user.type(password(), 'ab1');
    await user.type(confirm(), 'ab2');
    await user.click(submitButton());

    expect(fieldError(confirm())).toBe('비밀번호가 일치하지 않습니다.');
    expect(document.activeElement).toBe(confirm());
    expect(sent(SIGNUP)).toEqual([]);

    await user.type(password(), '3');
    expect(fieldError(confirm())).toBe('');
    await user.tab();
    expect(fieldError(confirm())).toBe('비밀번호가 일치하지 않습니다.');
  });

  it('통과하면 아이디와 비밀번호를 폼 데이터로 보내고 서버가 준 곳으로 이동한다', async () => {
    const { user, location, sent } = await open({
      [SIGNUP]: [{ body: { message: '가입 완료', redirectUrl: '/login' } }],
    });
    await fillValid(user);
    await user.click(submitButton());

    await waitFor(() => expect(location.assign).toHaveBeenCalledWith('/login'));
    expect(Array.from((sent(SIGNUP)[0] as FormData).entries())).toEqual([['username', 'abc'], ['password', 'ab1']]);
    expect(JSON.parse(sessionStorage.getItem('pendingToast')!)).toEqual({ m: '가입 완료', t: 'success' });
    expect(submitButton().disabled).toBe(true);
  });

  it('서버 오류에 field가 있으면 그 입력란에 보이고 초점을 옮긴다. 벗어나도 남는다', async () => {
    const { user } = await open({
      [SIGNUP]: [{ status: 400, body: { field: 'username', message: '이미 사용 중입니다.' } }],
    });
    await fillValid(user);
    await user.click(submitButton());

    await waitFor(() => expect(fieldError(username())).toBe('이미 사용 중입니다.'));
    expect(document.activeElement).toBe(username());
    expect(submitButton().disabled).toBe(false);
    await user.tab();
    expect(fieldError(username())).toBe('이미 사용 중입니다.');
  });

  it('서버 오류에 field가 없으면 버튼 위에 보인다', async () => {
    const { user } = await open({ [SIGNUP]: [{ status: 500, body: {} }] });
    await fillValid(user);
    await user.click(submitButton());

    await waitFor(() => expect(document.querySelector('.form-error')!.textContent).toBe('회원가입에 실패했습니다.'));
    expect(submitButton().disabled).toBe(false);
  });

  it.each([
    ['아직 받지 못했으면', new Promise<never>(() => {}), '가입 규칙을 불러오는 중입니다.'],
    ['받지 못했으면', { status: 500, body: {} }, '가입 규칙을 불러오지 못했습니다. 새로고침해 주세요.'],
  ])('가입 규칙을 %s 화면에 알리고 검사 없이 보내지 않는다', async (_, reply, message) => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    const { user, sent } = renderApp('/signup', { [RULES]: [reply] });

    await waitFor(() => expect(screen.getAllByText(message)).toHaveLength(2));
    await fillValid(user);
    await user.click(submitButton());

    expect(document.querySelector('.form-error')!.textContent).toBe(message);
    expect(sent(SIGNUP)).toEqual([]);
  });
});
