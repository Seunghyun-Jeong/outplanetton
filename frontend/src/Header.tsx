import { useEffect, useRef } from 'react';
import { Link, useLocation } from 'react-router';
import { ROUTES } from './routes';

/** 비로그인 헤더. templates/fragments/header.html의 비로그인 모습과 같게 둔다 */
export function Header() {
  const button = useRef<HTMLButtonElement>(null);
  const menu = useRef<HTMLDivElement>(null);
  const { key } = useLocation();

  useEffect(() => {
    window.dropdown.bind(button.current!, menu.current!);
  }, []);

  // 화면을 옮겨도 헤더는 남으므로 열린 메뉴를 직접 닫는다
  useEffect(() => {
    window.dropdown.close(menu.current!);
  }, [key]);

  return (
    <div className="header-wrap">
      <div className="header-bar">
        <div className="logo">
          <a href="/" className="logo-link">Outplanetton</a>
        </div>

        <div className="user-info">
          <span>
            <Link to={ROUTES.login}><button className="btn login-btn">로그인</button></Link>
          </span>

          <div className="hamburger-menu">
            <button id="hamburgerBtn" aria-label="메뉴" ref={button}>
              <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2"
                strokeLinecap="round">
                <line x1="3" y1="6" x2="21" y2="6" />
                <line x1="3" y1="12" x2="21" y2="12" />
                <line x1="3" y1="18" x2="21" y2="18" />
              </svg>
            </button>
            <div id="dropdownMenu" className="dropdown-content" style={{ display: 'none' }} ref={menu}>
              <Link to={ROUTES.signup}><button className="btn signup-btn">회원가입</button></Link>
            </div>
          </div>
        </div>
      </div>
    </div>
  );
}
