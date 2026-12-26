// 메인의 검색 탭. 검색어가 없으면 추천 격자, 있으면 계정, 해시태그, 게시글 결과를 보여 준다.
// 화면에 떠 있는 검색창의 여닫기도 여기서 한다.
(function () {
  'use strict';

  const DEBOUNCE_MS = 250;

  /**
   * el: 검색 탭 상자. restoreScroll: 코드로 스크롤을 옮기는 함수
   * 돌려주는 show, hide, retap은 메인의 탭 전환이 부른다.
   */
  window.createSearchPage = function (el, restoreScroll) {
    const bar = document.getElementById('searchBar');
    const input = document.getElementById('searchInput');
    const clearBtn = document.getElementById('searchClear');
    const recommend = el.querySelector('.search-recommend');
    const results = el.querySelector('.search-results');
    const resultsGrid = results.querySelector('.search-grid');
    const users = document.getElementById('searchUsers');
    const tags = document.getElementById('searchTags');
    const postsHead = document.getElementById('searchPostsHead');
    const empty = document.getElementById('searchEmpty');

    // 지금 화면에 반영한 검색어. 빈 문자열이면 추천
    let current = input.value.trim();
    let timer = null;
    let seq = 0;
    // 검색 결과를 보는 동안 기억해 두는 추천의 보던 위치
    let recommendScroll = 0;
    let recommendLoaded = recommend.hasAttribute('data-loaded');
    let visible = !el.hidden;
    let lastY = window.scrollY;

    function createList(root, params) {
      return createFeedList({
        container: root.querySelector('.search-grid'),
        sentinel: root.querySelector('.feed-sentinel'),
        loading: root.querySelector('.feed-loading'),
        params
      });
    }

    const recommendList = createList(recommend, () => 'tab=search');
    const resultsList = createList(results, () => 'tab=search&q=' + encodeURIComponent(current));

    function url() {
      return '/?tab=search' + (current ? '&q=' + encodeURIComponent(current) : '');
    }

    function setOpen(open) {
      bar.classList.toggle('open', open);
      // 숨은 검색창에 Tab 키로 초점이 가지 않게 한다
      bar.inert = !open;
      if (!open) input.blur();
    }

    function updateClear() {
      clearBtn.style.visibility = input.value ? 'visible' : 'hidden';
    }

    // 코드로 스크롤을 옮긴 것은 사용자가 내린 것이 아니라서 검색창이 들어가지 않게 기준을 같이 옮긴다
    function moveScroll(y) {
      restoreScroll(y);
      lastY = window.scrollY;
    }

    async function loadRecommend() {
      recommendLoaded = true;
      if (await recommendList.reload() === false) recommendLoaded = false;
    }

    function row(href, lead, title, sub) {
      const link = document.createElement('a');
      link.className = 'search-row';
      link.href = href;

      const body = document.createElement('div');
      const name = document.createElement('div');
      name.className = 'search-name';
      name.textContent = title;
      body.appendChild(name);
      if (sub) {
        const small = document.createElement('div');
        small.className = 'search-sub';
        small.textContent = sub;
        body.appendChild(small);
      }

      link.append(lead, body);
      return link;
    }

    function userRow(u) {
      const avatar = document.createElement('img');
      avatar.className = 'search-avatar';
      avatar.src = u.profileImageUrl || '/images/default-profile.svg';
      avatar.alt = '';
      return row('/profile/' + u.id, avatar, u.username);
    }

    function tagRow(t) {
      const icon = document.createElement('div');
      icon.className = 'search-tag-icon';
      icon.textContent = '#';
      return row('/?tag=' + encodeURIComponent(t.name), icon, '#' + t.name, '게시물 ' + t.postCount + '개');
    }

    function fillSection(box, label, rows) {
      box.replaceChildren();
      if (rows.length === 0) return;
      const head = document.createElement('div');
      head.className = 'search-section';
      head.textContent = label;
      box.append(head, ...rows);
    }

    function clearResults() {
      users.replaceChildren();
      tags.replaceChildren();
      resultsGrid.replaceChildren();
      postsHead.hidden = true;
      empty.hidden = true;
    }

    // 계정과 해시태그를 받는다. 실패하면 null
    async function fetchMatches(q) {
      try {
        const res = await fetch('/api/search?q=' + encodeURIComponent(q), { credentials: 'include' });
        if (!res.ok) throw new Error('failed to search');
        return await res.json();
      } catch (err) {
        console.error(err);
        return null;
      }
    }

    // posts: 게시글 결과를 받는 중인 Promise. 주소로 바로 열어 서버가 이미 그린 경우에는 없다
    async function showMatches(posts) {
      const mySeq = ++seq;
      empty.hidden = true;
      const [data, postsOk] = await Promise.all([fetchMatches(current), posts]);
      if (mySeq !== seq) return;

      // 실패한 검색 아래에 이전 검색어의 결과가 남으면 지금 검색어의 결과로 보인다
      if (!data || postsOk === false) {
        clearResults();
        showToast('검색에 실패했습니다.', 'error');
        return;
      }
      fillSection(users, '계정', data.users.map(userRow));
      fillSection(tags, '해시태그', data.hashtags.map(tagRow));
      const hasPosts = resultsGrid.querySelector('.post-summary') !== null;
      postsHead.hidden = !hasPosts;
      empty.hidden = hasPosts || data.users.length > 0 || data.hashtags.length > 0;
    }

    // 입력칸의 값을 화면에 반영한다
    function apply() {
      clearTimeout(timer);
      const q = input.value.trim();
      if (q === current) return;
      const wasRecommend = current === '';
      current = q;
      history.replaceState(history.state, '', url());
      recommend.hidden = q !== '';
      results.hidden = q === '';

      if (q) {
        if (wasRecommend) clearResults();
        showMatches(resultsList.reload());
        return;
      }
      seq += 1;
      if (recommendLoaded) moveScroll(recommendScroll);
      else loadRecommend();
    }

    input.addEventListener('input', () => {
      updateClear();
      clearTimeout(timer);
      if (input.value.trim() === '') {
        apply();
        return;
      }
      if (current === '') recommendScroll = window.scrollY;
      timer = setTimeout(apply, DEBOUNCE_MS);
    });

    clearBtn.addEventListener('click', () => {
      input.value = '';
      updateClear();
      apply();
      input.focus({ preventScroll: true });
    });

    // 내리면 헤더 안으로 들어가고, 맨 위로 돌아오면 다시 나온다
    window.addEventListener('scroll', () => {
      if (!visible) return;
      const y = window.scrollY;
      if (y <= 0) setOpen(true);
      else if (y > lastY) setOpen(false);
      lastY = y;
    }, { passive: true });

    updateClear();
    if (current) showMatches();

    const page = {
      el,
      scrollY: 0,
      url,
      show() {
        visible = true;
        if (current === '' && !recommendLoaded) loadRecommend();
        else moveScroll(page.scrollY);
        lastY = window.scrollY;
        setOpen(true);
        // 입력하다가 디바운스가 끝나기 전에 떠난 검색어
        apply();
      },
      hide() {
        visible = false;
        clearTimeout(timer);
        setOpen(false);
      },
      // 커서를 넣으면 휴대폰 키보드가 추천을 가리므로 처음 열 때는 넣지 않고 다시 누를 때만 넣는다
      retap() {
        setOpen(true);
        lastY = window.scrollY;
        input.focus({ preventScroll: true });
      },
      setQuery(q) {
        if (q.trim() === current) return;
        if (current === '') recommendScroll = window.scrollY;
        input.value = q;
        updateClear();
        apply();
      }
    };
    return page;
  };
})();
