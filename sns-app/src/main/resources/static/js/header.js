// 헤더의 동작(햄버거 메뉴, 로그아웃, 회원탈퇴).
// 헤더는 공용 fragment 인데 동작이 페이지마다 복사되어 있어서
// 새로 만든 페이지에서 빠지는 일이 있었다. 헤더가 스스로 동작을 챙기도록 여기에 모은다.
(function () {
  'use strict';

  // 휴대폰 폭 기준. style.css 미디어 쿼리와 같은 값이고, 스크립트 쪽 주인은 모든 화면에 실리는 여기다
  window.PHONE_MAX = 640;

  document.addEventListener('DOMContentLoaded', function () {
    const hamburgerBtn = document.getElementById('hamburgerBtn');
    const dropdownMenu = document.getElementById('dropdownMenu');
    const deleteAccountBtn = document.getElementById('deleteAccountBtn');

    // 햄버거 메뉴 열고 닫기. 바깥 클릭과 다른 드롭다운과의 관계는 dropdown.js가 맡는다
    if (hamburgerBtn && dropdownMenu) {
      dropdown.bind(hamburgerBtn, dropdownMenu);
    }

    // 로그아웃: 쿠키를 만료시키고 메인으로 보낸다.
    // 버튼이 헤더 바와 메뉴(좁은 화면용) 두 곳에 있어서, 동작은 여기 하나로 두고 data-logout이 붙은 버튼에 모두 건다.
    document.querySelectorAll('[data-logout]').forEach((btn) => {
      btn.addEventListener('click', () => {
        fetch('/api/users/logout', { method: 'POST', credentials: 'include' })
          .then(() => { window.location.href = '/'; })
          .catch(() => { window.location.href = '/'; });
      });
    });

    // 회원탈퇴
    if (deleteAccountBtn) {
      deleteAccountBtn.addEventListener('click', async () => {
        const days = deleteAccountBtn.dataset.graceDays;
        const ok = await confirmDialog(
          `탈퇴하면 프로필과 글이 바로 숨겨지고 ${days}일 뒤 완전히 삭제됩니다. 그전에 다시 로그인하면 취소할 수 있습니다.`,
          { okText: '탈퇴', danger: true });
        if (!ok) return;

        try {
          const res = await fetch('/api/users/me', { method: 'DELETE', credentials: 'include' });
          if (res.ok) {
            toastAfterReload(`탈퇴를 요청했습니다. ${days}일 안에 다시 로그인하면 취소할 수 있습니다.`);
            window.location.href = '/login';
          } else {
            const data = await res.json();
            showToast(data.message || '회원 탈퇴에 실패했습니다.', 'error');
          }
        } catch (err) {
          showToast('에러가 발생했습니다.', 'error');
        }
      });
    }
  });
})();
