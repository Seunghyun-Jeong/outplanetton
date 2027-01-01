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

    // 버튼이 헤더 바와 메뉴(좁은 화면용) 두 곳에 있어서, data-logout이 붙은 버튼에 모두 건다.
    document.querySelectorAll('[data-logout]').forEach((btn) => {
      btn.addEventListener('click', account.logout);
    });

    if (deleteAccountBtn) {
      deleteAccountBtn.addEventListener('click', () => account.withdraw(deleteAccountBtn.dataset.graceDays));
    }
  });
})();
