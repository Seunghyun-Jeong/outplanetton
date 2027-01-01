import { screen, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { renderApp } from './testApp';

const LOGIN = 'POST /api/users/login';

// 헤더에도 "로그인" 버튼이 있어 폼의 전송 버튼은 따로 찾는다
const submitButton = () => document.querySelector<HTMLButtonElement>('#loginForm [type="submit"]')!;
const formError = () => document.querySelector('.form-error')!.textContent;

describe('로그인', () => {
  it('빈 입력이면 요청 없이 안내하고 빈 입력란으로 초점을 옮긴다', async () => {
    const { user, sent } = renderApp('/login', {});
    await user.type(await screen.findByLabelText('아이디'), 'someone');
    await user.click(submitButton());

    expect(formError()).toBe('아이디와 비밀번호를 모두 입력해주세요.');
    expect(document.activeElement).toBe(screen.getByLabelText('비밀번호'));
    expect(sent(LOGIN)).toEqual([]);
  });

  it('성공하면 토스트를 남기고 홈을 전체 페이지로 연다', async () => {
    const { user, location, sent } = renderApp('/login', { [LOGIN]: [{ body: { message: '로그인 성공' } }] });
    await user.type(await screen.findByLabelText('아이디'), 'someone');
    await user.type(screen.getByLabelText('비밀번호'), 'secret');
    await user.click(submitButton());

    await waitFor(() => expect(location.assign).toHaveBeenCalledWith('/'));
    expect(JSON.parse(sessionStorage.getItem('pendingToast')!)).toEqual({ m: '로그인 성공', t: 'success' });
    expect(JSON.parse(sent(LOGIN)[0] as string))
      .toEqual({ username: 'someone', password: 'secret', cancelWithdrawal: false });
    expect(submitButton().disabled).toBe(true);
  });

  it.each([
    [401, '아이디 또는 비밀번호를 잘못 입력하셨습니다.'],
    [429, '시도가 많습니다. 10분 뒤에 다시 시도해 주세요.'],
  ])('%i 응답이면 서버 문구를 버튼 위에만 보이고 다시 누를 수 있게 한다', async (status, message) => {
    const { user } = renderApp('/login', { [LOGIN]: [{ status, body: { message } }] });
    await user.type(await screen.findByLabelText('아이디'), 'someone');
    await user.type(screen.getByLabelText('비밀번호'), 'wrong');
    await user.click(submitButton());

    await waitFor(() => expect(formError()).toBe(message));
    expect(submitButton().disabled).toBe(false);
    expect(document.querySelector('[aria-invalid]')).toBeNull();
  });

  it('서버에 닿지 못하면 안내하고 다시 누를 수 있게 한다', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    const { user } = renderApp('/login', { [LOGIN]: [new TypeError('failed to fetch')] });
    await user.type(await screen.findByLabelText('아이디'), 'someone');
    await user.type(screen.getByLabelText('비밀번호'), 'secret');
    await user.click(submitButton());

    await waitFor(() => expect(formError()).toBe('서버 오류로 로그인에 실패했습니다.'));
    expect(submitButton().disabled).toBe(false);
  });

  it('응답이 오기 전에는 버튼을 비활성화해 요청이 한 번만 나간다', async () => {
    const { user, sent } = renderApp('/login', { [LOGIN]: [new Promise<never>(() => {})] });
    await user.type(await screen.findByLabelText('아이디'), 'someone');
    await user.type(screen.getByLabelText('비밀번호'), 'secret');
    await user.click(submitButton());

    await waitFor(() => expect(submitButton().disabled).toBe(true));
    await user.click(submitButton());
    expect(sent(LOGIN)).toHaveLength(1);
  });

  it('탈퇴 유예 회원이 확인하면 처음 입력한 값으로 탈퇴를 취소하며 다시 보낸다', async () => {
    const { user, location, sent } = renderApp('/login', {
      [LOGIN]: [
        { status: 409, body: { message: '탈퇴를 요청한 계정입니다.', withdrawalPending: true } },
        { body: { message: '로그인 성공' } },
      ],
    });
    await user.type(await screen.findByLabelText('아이디'), 'someone');
    await user.type(screen.getByLabelText('비밀번호'), 'secret');
    await user.click(submitButton());
    const confirm = await screen.findByRole('button', { name: '탈퇴 취소' });
    expect(formError()).toBe('');
    await user.type(screen.getByLabelText('아이디'), 'changed');
    await user.click(confirm);

    await waitFor(() => expect(location.assign).toHaveBeenCalledWith('/'));
    expect(JSON.parse(sent(LOGIN)[1] as string))
      .toEqual({ username: 'someone', password: 'secret', cancelWithdrawal: true });
  });

  it('탈퇴 취소 확인창을 닫으면 다시 보내지 않는다', async () => {
    const { user, sent } = renderApp('/login', {
      [LOGIN]: [{ status: 409, body: { message: '탈퇴를 요청한 계정입니다.', withdrawalPending: true } }],
    });
    await user.type(await screen.findByLabelText('아이디'), 'someone');
    await user.type(screen.getByLabelText('비밀번호'), 'secret');
    await user.click(submitButton());
    await user.click(await screen.findByRole('button', { name: '닫기' }));

    expect(sent(LOGIN)).toHaveLength(1);
    expect(submitButton().disabled).toBe(false);
  });
});

describe('로그인 여부', () => {
  it.each(['/login', '/signup'])('로그인한 사람이 %s를 열면 화면을 그리지 않고 홈으로 바꾼다', async (path) => {
    const { location } = renderApp(path, {
      'GET /api/users/me': [{ body: { id: 1, username: 'someone', role: 'USER' } }],
      'GET /api/users/signup-rules': [new Promise<never>(() => {})],
    });

    await waitFor(() => expect(location.replace).toHaveBeenCalledWith('/'));
    expect(document.querySelector('form')).toBeNull();
    expect(document.querySelector('.header-wrap')).toBeNull();
  });

  it.each([
    ['서버 오류', { status: 500, body: { message: '서버 오류' } }],
    ['연결 실패', new TypeError('failed to fetch')],
  ])('내 정보 확인이 %s여도 로그인 화면을 쓸 수 있다', async (_, reply) => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    renderApp('/login', { 'GET /api/users/me': [reply] });

    expect(await screen.findByLabelText('아이디')).toBeTruthy();
  });

  it('비로그인 헤더에는 로고, 로그인, 메뉴 안의 회원가입이 있다', async () => {
    const { user } = renderApp('/login', {});
    await screen.findByLabelText('아이디');
    const menu = document.getElementById('dropdownMenu')!;

    expect(document.querySelector('.logo-link')!.getAttribute('href')).toBe('/');
    expect(document.querySelector('.user-info a[href="/login"] .login-btn')).toBeTruthy();
    expect(menu.querySelector('a[href="/signup"] .signup-btn')).toBeTruthy();
    await user.click(screen.getByRole('button', { name: '메뉴' }));
    expect(menu.style.display).toBe('block');
  });
});
