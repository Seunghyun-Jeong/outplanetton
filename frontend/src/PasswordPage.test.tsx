import { screen, waitFor } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { loggedIn, renderApp } from './testApp';

const RULES = {
  body: {
    username: {
      min: 4, max: 10, regex: '^[a-z0-9]+$', hint: '영문 소문자, 숫자 4~10자',
      lengthMessage: '길이 오류', patternMessage: '문자 오류',
    },
    passwordConditions: [
      { label: '8~15자', regex: '^.{8,15}$' },
      { label: '숫자', regex: '\\d' },
    ],
  },
};
const CHANGE = 'PUT /api/users/password';

async function open(replies: Parameters<typeof renderApp>[1] = {}) {
  const app = renderApp('/password', { ...loggedIn(), 'GET /api/users/signup-rules': [RULES], ...replies });
  await screen.findByRole('heading', { name: '비밀번호 변경' });
  return app;
}

const current = () => screen.getByLabelText('현재 비밀번호') as HTMLInputElement;
const next = () => screen.getByLabelText('새 비밀번호') as HTMLInputElement;
const confirm = () => screen.getByLabelText('새 비밀번호 확인') as HTMLInputElement;
const button = () => screen.getByRole('button', { name: '변경하기' }) as HTMLButtonElement;

async function fill(user: Awaited<ReturnType<typeof open>>['user']) {
  await screen.findByText('8~15자');
  await user.type(current(), 'Oldpass12!');
  await user.type(next(), 'newpass123');
  await user.type(confirm(), 'newpass123');
}

describe('비밀번호 변경 화면', () => {
  it('비로그인이면 화면 대신 홈으로 보낸다', async () => {
    const { location, sockets } = renderApp('/password', {});

    await waitFor(() => expect(location.replace).toHaveBeenCalledWith('/'));
    expect(screen.queryByRole('heading')).toBeNull();
    expect(screen.queryByText('Outplanetton')).toBeNull();
    expect(sockets).toHaveLength(0);
  });

  it('조건을 채우는 대로 충족으로 표시한다', async () => {
    const { user } = await open();
    await screen.findByText('8~15자');

    await user.type(next(), '1');

    const items = screen.getAllByRole('listitem');
    expect(items.map((item) => item.className)).toEqual(['', 'met']);
    expect(items.map((item) => item.querySelector('.sr-only')!.textContent)).toEqual(['미충족', '충족']);
  });

  it('비밀번호가 다르면 벗어날 때 알리고, 전송하지 않는다', async () => {
    const { user, sent } = await open();
    await fill(user);

    await user.type(confirm(), 'x');
    await user.tab();
    expect(screen.getByText('비밀번호가 일치하지 않습니다.')).toBeTruthy();

    await user.click(button());
    expect(document.activeElement).toBe(confirm());
    expect(sent(CHANGE)).toHaveLength(0);
  });

  it('현재 비밀번호를 비우고 보내면 그 입력란에 알리고 전송하지 않는다', async () => {
    const { user, sent } = await open();
    await screen.findByText('8~15자');

    await user.click(button());

    expect(screen.getByText('현재 비밀번호를 입력해주세요.')).toBeTruthy();
    expect(next().getAttribute('aria-invalid')).toBe('true');
    expect(document.activeElement).toBe(current());
    expect(sent(CHANGE)).toHaveLength(0);
  });

  it.each([
    ['currentPassword', '현재 비밀번호가 일치하지 않습니다.', current],
    ['newPassword', '현재 비밀번호와 다른 비밀번호를 입력해주세요.', next],
  ])('서버의 %s 오류는 그 입력란에 보이고 초점을 옮긴다', async (field, message, input) => {
    const { user, location } = await open({ [CHANGE]: [{ status: 400, body: { field, message } }] });
    await fill(user);

    await user.click(button());

    expect(await screen.findByText(message)).toBeTruthy();
    expect(input().getAttribute('aria-invalid')).toBe('true');
    expect(document.activeElement).toBe(input());
    expect(button().disabled).toBe(false);
    expect(location.assign).not.toHaveBeenCalled();
  });

  it('성공하면 안내를 남기고 내 프로필로 이동한다', async () => {
    const { user, location, sent } = await open({ [CHANGE]: [{ body: { message: '비밀번호를 변경했습니다.' } }] });
    await fill(user);

    await user.click(button());

    await waitFor(() => expect(location.assign).toHaveBeenCalledWith('/profile/7'));
    expect(JSON.parse(sent(CHANGE)[0] as string))
      .toEqual({ currentPassword: 'Oldpass12!', newPassword: 'newpass123' });
    expect(sessionStorage.getItem('pendingToast')).toContain('비밀번호를 변경했습니다.');
    expect(button().disabled).toBe(true);
  });

  it('전송 중에는 다시 누를 수 없다', async () => {
    const { user, sent } = await open({ [CHANGE]: [new Promise<never>(() => {})] });
    await fill(user);

    await user.click(button());

    await waitFor(() => expect(button().disabled).toBe(true));
    expect(sent(CHANGE)).toHaveLength(1);
  });

  it('비밀번호 규칙을 못 받으면 안내하고 전송하지 않는다', async () => {
    const { user, sent } = await open({
      'GET /api/users/signup-rules': [{ status: 500, body: { message: '오류' } }],
    });
    const message = '비밀번호 규칙을 불러오지 못했습니다. 새로고침해 주세요.';
    expect(await screen.findByText(message)).toBeTruthy();

    await user.type(current(), 'Oldpass12!');
    await user.click(button());

    expect(screen.getAllByText(message)).toHaveLength(2);
    expect(sent(CHANGE)).toHaveLength(0);
  });
});

describe('로그인한 사람', () => {
  it.each(['/login', '/signup'])('%s을 열면 화면 대신 홈으로 보낸다', async (path) => {
    const { location } = renderApp(path, loggedIn());

    await waitFor(() => expect(location.replace).toHaveBeenCalledWith('/'));
    expect(screen.queryByRole('heading')).toBeNull();
  });
});
