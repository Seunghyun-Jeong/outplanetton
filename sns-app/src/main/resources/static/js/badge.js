// 헤더 배지(DM, 알림)의 숫자 표시. 두 배지가 같은 규칙을 써야 해서 여기 한 곳에 둔다.
(function () {
  'use strict';

  // request는 조회에 쓸 fetch. DM 배지는 401 갱신이 붙은 dmFetch를 넘긴다
  window.createBadge = function (el, url, request = fetch) {
    let version = 0;   // 늦게 온 조회 응답이 그 사이의 새 값(푸시, 더 나중에 보낸 조회)을 덮지 않게 본다

    function show(count) {
      if (count > 0) {
        el.textContent = count > 99 ? '99+' : count;
        el.style.display = 'flex';
      } else {
        el.style.display = 'none';
      }
    }

    return {
      async load() {
        const mine = ++version;
        try {
          const res = await request(url, { credentials: 'include' });
          const count = res.ok ? (await res.json()).count : 0;   // 세지 못하면 배지를 숨긴다
          if (mine === version) show(count);
        } catch (e) { /* 배지는 실패해도 조용히 넘어간다 */ }
      },
      set(count) {
        version++;
        show(count);
      }
    };
  };
})();
