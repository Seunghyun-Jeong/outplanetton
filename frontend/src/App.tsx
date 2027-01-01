import { useEffect } from 'react';
import { Outlet, Route, Routes, useLocation } from 'react-router';
import { ChatListPage } from './ChatListPage';
import { ChatRoomPage } from './ChatRoomPage';
import { useMe } from './api';
import { Header } from './Header';
import { LoginPage } from './LoginPage';
import { PasswordPage } from './PasswordPage';
import { PushProvider } from './PushProvider';
import { ROUTES } from './routes';
import { SignupPage } from './SignupPage';

export function App() {
  // 같은 화면의 링크를 다시 눌러도 전체 페이지를 열 때처럼 빈 폼이 되게 이동마다 새로 만든다
  const { key } = useLocation();
  const me = useMe();

  // 확인하기 전에 그리면 열 수 없는 사람에게 폼이 번쩍였다가 사라진다
  if (me.isPending) return null;

  return (
    <Routes>
      <Route element={<Page allowed={!me.data} otherwise="/" />}>
        <Route path={ROUTES.login} element={<LoginPage key={key} />} />
        <Route path={ROUTES.signup} element={<SignupPage key={key} />} />
      </Route>
      <Route element={<Page allowed={!!me.data} otherwise="/" />}>
        <Route path={ROUTES.password} element={<PasswordPage key={key} />} />
      </Route>
      <Route element={<Page allowed={!!me.data} otherwise={ROUTES.login} />}>
        <Route path={ROUTES.chat} element={<ChatListPage />} />
        <Route path={`${ROUTES.chat}/:roomId`} element={<ChatRoomPage key={key} />} />
      </Route>
      <Route path="*" element={<NotFound />} />
    </Routes>
  );
}

/** 열 수 있으면 헤더와 화면을 그리고, 아니면 otherwise로 보낸다 */
function Page({ allowed, otherwise }: { allowed: boolean; otherwise: string }) {
  useEffect(() => {
    // 홈처럼 Thymeleaf인 곳이 있어 전체 페이지 이동이다. 뒤로 가기로 돌아오지 않게 replace
    if (!allowed) window.location.replace(otherwise);
  }, [allowed, otherwise]);

  if (!allowed) return null;

  return (
    <PushProvider>
      <Header />
      <Outlet />
    </PushProvider>
  );
}

/** 본 앱의 NotFoundPageRedirect와 같게 안내를 남기고 홈으로 보낸다 */
function NotFound() {
  useEffect(() => {
    window.location.replace('/?notice=not-found');
  }, []);
  return null;
}
