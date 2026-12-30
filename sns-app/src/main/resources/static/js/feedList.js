// 게시글 카드 목록을 서버가 그린 카드 조각(/feed, 저장 목록)으로 채운다.
//
// 메인 피드와 프로필의 게시글이 같이 쓴다. 다음 페이지 받기, 첫 페이지로 갈아 끼우기,
// 늦게 온 응답 버리기를 화면마다 따로 두면 한쪽만 고쳐지므로 여기 한 곳에만 둔다.
// 탭 전환이나 새 글 확인처럼 메인 피드에만 있는 일은 메인 피드가 이 목록을 써서 한다.
(function () {
  'use strict';

  /**
   * container: 카드가 들어가는 상자. 첫 페이지는 서버가 그려 두고, data-next로 다음 페이지 요청에 붙일 값을 알려 준다
   * sentinel:  목록 바로 아래 빈 칸. 보이면 다음 페이지를 받는다
   * loading:   불러오는 동안 보여줄 요소 (없어도 된다)
   * params:    지금 보는 피드의 조건을 쿼리 문자열로 돌려주는 함수 (tab, tag, 사용자 등)
   * url:       카드 조각을 주는 주소. 프로필의 저장됨 탭만 다르다
   */
  window.createFeedList = function ({ container, sentinel, loading, params, url = '/feed' }) {
    // 커서의 모양은 피드마다 달라 서버가 정한다. 받은 값을 그대로 붙여 요청하고, null이면 끝이다
    let next = container.getAttribute('data-next');
    let isLoading = false;

    // 첫 페이지로 갈아 끼울 때마다 올라간다. 요청을 보낼 때 값을 잡아두고 응답이 왔을 때 달라져 있으면 버린다.
    // 이게 없으면 이전 피드의 다음 페이지나 먼저 요청한 피드의 응답이 늦게 도착해 새 피드에 섞인다.
    let seq = 0;

    function showLoading(on) {
      if (loading) loading.style.display = on ? 'block' : 'none';
    }

    function nextIn(root) {
      const meta = root.querySelector('.feed-page-meta');
      return meta ? meta.getAttribute('data-next') : null;
    }

    // 새 글 확인에 넘기는 맨 위 카드의 자리 (작성 시각, id)
    function afterCursor(card) {
      return card
        ? `&afterAt=${encodeURIComponent(card.dataset.createdAt)}&afterId=${card.dataset.postId}`
        : '';
    }

    // cursor가 없으면 첫 페이지
    async function fetchCards(cursor) {
      const response = await fetch(`${url}?${params()}${cursor ? '&' + cursor : ''}`, { credentials: 'include' });
      if (!response.ok) throw new Error('failed to load feed');
      const temp = document.createElement('div');
      temp.innerHTML = await response.text();
      return temp;
    }

    async function loadNext() {
      if (isLoading || !next) return;
      isLoading = true;
      showLoading(true);
      const mySeq = seq;

      try {
        const temp = await fetchCards(next);
        if (mySeq !== seq) return;

        // 저장해 둔 글 목록이 만료됐거나 최신순 피드로 대신하면 다른 목록으로 이어져 본 글이 또 올 수 있다
        const shown = new Set([...container.querySelectorAll('.post-summary')].map(card => card.dataset.postId));
        const cards = [...temp.querySelectorAll('.post-summary')].filter(card => !shown.has(card.dataset.postId));

        // 이벤트는 새 카드에만 연결한다 (붙이기 전에 연결해도 이동 후 그대로 유지됨)
        initPostCards(temp);
        cards.forEach(card => container.appendChild(card));
        next = nextIn(temp);
      } catch (err) {
        console.error(err);
        if (mySeq === seq) next = null;
      } finally {
        if (mySeq === seq) {
          isLoading = false;
          showLoading(false);
          end.check();   // 붙인 페이지가 짧거나 없어 끝이 여전히 보이면 이어서 채운다
        }
      }
    }

    // 상자만 첫 페이지로 갈아 끼운다. 페이지 전체를 다시 불러오지 않는다. 받지 못했으면 false
    async function reload() {
      seq += 1;
      const mySeq = seq;
      next = null;
      isLoading = true;
      showLoading(true);

      // 숨은 탭의 상자를 받을 때 보고 있는 다른 탭의 위치를 옮기지 않는다
      if (container.offsetParent !== null) {
        window.scrollTo(0, 0);
        // 스크롤을 코드로 되돌린 것이라 배경 별은 따라오지 않게 한다
        if (window.starfieldRebase) window.starfieldRebase();
      }

      try {
        const temp = await fetchCards(null);
        if (mySeq !== seq) return;

        initPostCards(temp);
        container.replaceChildren(...temp.childNodes);
        next = nextIn(container);
      } catch (err) {
        console.error(err);
        if (mySeq === seq) {
          showToast('피드를 불러오지 못했습니다.', 'error');
          return false;
        }
      } finally {
        if (mySeq === seq) {
          isLoading = false;
          showLoading(false);
          end.check();   // 새 첫 페이지가 짧으면 바로 다음 페이지를 채운다
        }
      }
    }

    const end = watchListEnd(sentinel, loadNext);
    end.check();   // 첫 화면이 짧아 스크롤이 없을 때도 채운다

    return {
      reload,
      afterCursor,
      firstCard: () => container.querySelector('.post-summary'),
      isLoading: () => isLoading,
      // 응답을 기다리는 사이 피드가 바뀌었는지 확인할 때 쓴다
      seq: () => seq
    };
  };
})();
