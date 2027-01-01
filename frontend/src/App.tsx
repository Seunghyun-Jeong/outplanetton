import { useEffect } from 'react';
import { Route, Routes, useLocation } from 'react-router';
import { useMe } from './api';
import { Header } from './Header';
import { LoginPage } from './LoginPage';
import { ROUTES } from './routes';
import { SignupPage } from './SignupPage';

export function App() {
  // 같은 화면의 링크를 다시 눌러도 전체 페이지를 열 때처럼 빈 폼이 되게 이동마다 새로 만든다
  const { key } = useLocation();
  const me = useMe();

  useEffect(() => {
    // 홈은 Thymeleaf라 전체 페이지 이동이다. 뒤로 가기로 돌아오지 않게 replace
    if (me.data) window.location.replace('/');
  }, [me.data]);

  // 확인하기 전에 그리면 로그인한 사람에게 폼이 번쩍였다가 사라진다
  if (me.isPending || me.data) return null;

  return (
    <>
      <Header />
      <Routes>
        <Route path={ROUTES.login} element={<LoginPage key={key} />} />
        <Route path={ROUTES.signup} element={<SignupPage key={key} />} />
      </Routes>
    </>
  );
}
