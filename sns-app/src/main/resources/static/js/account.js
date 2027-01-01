// 로그아웃과 회원탈퇴의 주인. Thymeleaf 헤더(header.js)와 React 헤더가 같이 쓴다.
(function () {
  'use strict';

  // 쿠키를 만료시키고 메인으로 보낸다
  function logout() {
    fetch('/api/users/logout', { method: 'POST', credentials: 'include' })
      .then(() => { window.location.href = '/'; })
      .catch(() => { window.location.href = '/'; });
  }

  /** graceDays는 확인창과 안내에 쓰는 유예 일수. 서버가 준 값을 넘긴다 */
  async function withdraw(graceDays) {
    const ok = await confirmDialog(
      `탈퇴하면 프로필과 글이 바로 숨겨지고 ${graceDays}일 뒤 완전히 삭제됩니다. 그전에 다시 로그인하면 취소할 수 있습니다.`,
      { okText: '탈퇴', danger: true });
    if (!ok) return;

    try {
      const res = await fetch('/api/users/me', { method: 'DELETE', credentials: 'include' });
      if (res.ok) {
        toastAfterReload(`탈퇴를 요청했습니다. ${graceDays}일 안에 다시 로그인하면 취소할 수 있습니다.`);
        window.location.href = '/login';
      } else {
        const data = await res.json();
        showToast(data.message || '회원 탈퇴에 실패했습니다.', 'error');
      }
    } catch (err) {
      showToast('에러가 발생했습니다.', 'error');
    }
  }

  window.account = { logout, withdraw };
})();
