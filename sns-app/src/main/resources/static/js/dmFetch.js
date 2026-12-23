// DM 앱(/api/chats) 호출의 주인. DM 앱은 토큰을 갱신하지 못하므로 401이면 본 앱에서 갱신하고 한 번만 다시 보낸다.
(function () {
  'use strict';

  let refreshing = null;   // 진행 중인 갱신. 동시에 401을 받은 요청들이 같이 기다린다

  function refresh() {
    if (!refreshing) {
      refreshing = fetch('/api/auth/refresh', { method: 'POST', credentials: 'include' })
        .then(res => res.ok, () => false)
        .finally(() => { refreshing = null; });
    }
    return refreshing;
  }

  window.dmFetch = async function (url, options) {
    const request = { ...options, credentials: 'include' };
    const res = await fetch(url, request);
    if (res.status !== 401 || !(await refresh())) return res;
    return fetch(url, request);
  };

  // task가 도는 동안 온 호출은 끝난 뒤 한 번으로 합친다. DM 배지 신호가 몰려도 조회가 겹치지 않고,
  // 마지막 신호 뒤에 시작한 조회가 반드시 하나 있다
  window.coalesceCalls = function (task) {
    let running = false;
    let again = false;
    return async function () {
      if (running) {
        again = true;
        return;
      }
      running = true;
      do {
        again = false;
        await task();
      } while (again);
      running = false;
    };
  };
})();
