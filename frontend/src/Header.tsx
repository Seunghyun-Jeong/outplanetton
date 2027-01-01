import { useEffect, useRef, useState } from 'react';
import { Link, useLocation } from 'react-router';
import { useMe } from './api';
import { NotificationMenu } from './NotificationMenu';
import { ROUTES } from './routes';

/** templates/fragments/header.html과 같게 둔다. React 화면이 아닌 곳은 전체 페이지 이동이라 <a>다 */
export function Header() {
  const me = useMe().data;
  const button = useRef<HTMLButtonElement>(null);
  const menu = useRef<HTMLDivElement>(null);
  const { key } = useLocation();
  const [chatLabel, setChatLabel] = useState('');
  const [notiLabel, setNotiLabel] = useState('');
  const [chatBadge] = useState(() => window.createBadge(setChatLabel, '/api/chats/unread-count', window.dmFetch));
  const [notiBadge] = useState(() => window.createBadge(setNotiLabel, '/api/notifications/unread-count'));
  const [loadChat] = useState(() => window.coalesceCalls(chatBadge.load));
  const loggedIn = !!me;

  useEffect(() => {
    window.dropdown.bind(button.current!, menu.current!);
  }, []);

  // 화면을 옮겨도 헤더는 남으므로 열린 메뉴를 직접 닫는다
  useEffect(() => {
    window.dropdown.close(menu.current!);
  }, [key]);

  useEffect(() => {
    if (!loggedIn) return;
    function loadAll() {
      loadChat();
      notiBadge.load();
    }
    loadAll();
    const push = window.connectPushSocket({
      onMessage(data) {
        if (data.type === 'chat-badge') loadChat(); // 신호만 온다. 숫자는 DM 앱에 묻는다
        else if (data.type === 'noti-badge') notiBadge.set(data.count || 0);
      },
      onReconnect: loadAll,
    });
    return () => push.close();
  }, [loggedIn, loadChat, notiBadge]);

  return (
    <div className="header-wrap">
      <div className="header-bar">
        <div className="logo">
          <a href="/" className="logo-link">Outplanetton</a>
        </div>

        <div className="user-info">
          {me && (
            <>
              <a href="/chat" className="noti-btn chat-header-link" aria-label="메시지">
                <svg viewBox="0 0 24 24" width="24" height="24" fill="none" stroke="currentColor" strokeWidth="2"
                  strokeLinecap="round" strokeLinejoin="round">
                  <path d="M4.5 16.5c-1.5 1.26-2 5-2 5s3.74-.5 5-2c.71-.84.7-2.13-.09-2.91a2.18 2.18 0 0 0-2.91-.09z" />
                  <path d="m12 15-3-3a22 22 0 0 1 2-3.95A12.88 12.88 0 0 1 22 2c0 2.72-.78 7.5-6 11a22.35 22.35 0 0 1-4 2z" />
                  <path d="M9 12H4s.55-3.03 2-4c1.62-1.08 5 0 5 0" />
                  <path d="M12 15v5s3.03-.55 4-2c1.08-1.62 0-5 0-5" />
                </svg>
                <span id="chatBadge" className="noti-badge" style={{ display: chatLabel ? 'flex' : 'none' }}>
                  {chatLabel}
                </span>
              </a>

              <NotificationMenu badgeLabel={notiLabel} onRead={() => notiBadge.set(0)} />

              {/* 좁은 화면에서는 이 묶음을 숨기고, 같은 동작을 메뉴 안의 "내 프로필", "로그아웃"으로 옮긴다 */}
              <span className="header-account">
                <a href={`/profile/${me.id}`} className="username">{me.username}</a>
                <button className="btn logout-btn" data-logout onClick={window.account.logout}>로그아웃</button>
              </span>
            </>
          )}

          {!me && (
            <span>
              <Link to={ROUTES.login}><button className="btn login-btn">로그인</button></Link>
            </span>
          )}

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
              {me ? (
                <>
                  <a href={`/profile/${me.id}`} className="menu-narrow-only"><button className="btn">내 프로필</button></a>
                  <a href="/post"><button className="btn write-btn">게시글 작성</button></a>
                  {me.role === 'ADMIN' && (
                    <>
                      <a href="/admin/reports"><button className="btn">신고 확인</button></a>
                      <a href="/admin/suspended-users"><button className="btn">정지 유저 목록</button></a>
                    </>
                  )}
                  <button className="btn menu-narrow-only" data-logout onClick={window.account.logout}>로그아웃</button>
                  <Link to={ROUTES.password}><button className="btn">비밀번호 변경</button></Link>
                  <button id="deleteAccountBtn" className="btn delete-btn"
                    onClick={() => window.account.withdraw(me.withdrawalGraceDays)}>회원탈퇴</button>
                </>
              ) : (
                <Link to={ROUTES.signup}><button className="btn signup-btn">회원가입</button></Link>
              )}
            </div>
          </div>
        </div>
      </div>
    </div>
  );
}
