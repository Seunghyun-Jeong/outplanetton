(function () {
  // 피드와 프로필의 게시글 카드에 상대 시간, 좋아요, 저장, 닉네임 클릭을 연결한다.
  // 무한 스크롤로 새로 불러온 카드에도 그대로 다시 적용할 수 있게 범위를 받는다.

  // 좋아요 수가 이 값 이상이면 별 밝기가 한 단계씩 오른다: 0개 / 1~4 / 5~19 / 20~99 / 100 이상 → 0~4단계.
  // 비례로 하지 않는 이유: 0개와 수천 개가 섞이면 비례로는 거의 다 어둡고 한두 개만 눈부시다. 실제 별 밝기 등급도 로그 단위다.
  // 상대 순위가 아니라 고정 숫자인 이유: 누구의 피드에서든 같은 글은 같은 밝기이고, 순위를 계산할 필요가 없다.
  const STAR_LEVEL_FROM = [1, 5, 20, 100];

  function starLevel(count) {
    return STAR_LEVEL_FROM.filter(min => count >= min).length;
  }

  // 카드의 좋아요 수 글자와 별 단계(CSS가 data-star-level을 보고 별 모양을 정한다)를 같이 바꾼다
  function setCardLikeCount(card, count) {
    card.querySelector('.feed-like-count').textContent = count;
    card.dataset.starLevel = starLevel(count);
  }

  function setCardLiked(card, liked) {
    const btn = card.querySelector('.feed-like-btn');
    if (btn.classList.contains('liked') === liked) return; // 이미 같은 상태면 숫자를 또 바꾸지 않는다
    btn.classList.toggle('liked', liked);
    const count = parseInt(card.querySelector('.feed-like-count').textContent);
    setCardLikeCount(card, Math.max(0, count + (liked ? 1 : -1)));
  }

  // 누른 상태를 그 글의 카드에 반영한다. 피드의 별 클릭과 상세 모달의 별 클릭이 같이 쓴다.
  // 같은 글의 카드가 탭마다(홈, 팔로잉, 검색) 있을 수 있어 모두 바꾼다
  function setPostLiked(postId, liked) {
    document.querySelectorAll(`.post-summary[data-post-id="${postId}"]`).forEach(card => setCardLiked(card, liked));
  }

  // 누른 상태의 반대를 요청한다. 토글이 아니라 켜기(PUT)와 취소(DELETE)를 나눠, 같은 요청이 여러 번 가도 결과가 같다
  function requestToggle(url, on) {
    return fetch(url, { method: on ? 'DELETE' : 'PUT', credentials: 'include' });
  }

  // 피드의 별, 상세 모달의 별, 댓글의 별이 같이 쓴다
  function requestLike(url, btn) {
    return requestToggle(url, btn.classList.contains('liked'));
  }

  function showToggleFailure(response, fallback) {
    showToast(response.status === 401 || response.status === 403 ? '로그인이 필요합니다.' : fallback, 'error');
  }

  // 저장 버튼도 같은 글의 카드와 상세 모달에 함께 있을 수 있어 모두 바꾼다
  function setPostBookmarked(postId, bookmarked) {
    document.querySelectorAll(`.bookmark-btn[data-post-id="${postId}"]`).forEach(btn => {
      btn.setAttribute('aria-pressed', bookmarked);
      btn.setAttribute('aria-label', bookmarked ? '저장 취소' : '저장');
    });
  }

  // 피드 카드와 상세 모달의 저장 버튼이 같이 쓴다
  async function toggleBookmark(btn) {
    const postId = btn.getAttribute('data-post-id');
    try {
      const response = await requestToggle('/api/posts/' + postId + '/bookmark', btn.getAttribute('aria-pressed') === 'true');
      if (!response.ok) {
        showToggleFailure(response, '저장 처리에 실패했습니다.');
        return;
      }
      const data = await response.json();
      setPostBookmarked(postId, data.bookmarked);
    } catch (err) { console.error(err); showToast('저장 처리 중 오류가 발생했습니다.', 'error'); }
  }

  const FLASH_MS = 700;
  const REDUCED_MOTION = window.matchMedia('(prefers-reduced-motion: reduce)');
  // 틀(frameEl, 모달은 사진 틀, 피드는 카드)별로 돌고 있는 둘레 빛 움직임. 연달아 누르면 이전 것을 정리하고 새로 시작한다
  const flashing = new WeakMap();

  // 좋아요를 누른 순간 별(starBtn)에서 둥근 빛이 퍼지고, 그 글의 틀(frameEl) 둘레가 잠깐 밝아졌다가 원래 밝기로 돌아온다.
  // 원래 밝기를 읽지 않고 중간 키프레임 하나만 두는 이유: 좋아요로 단계가 올랐다면 돌아갈 곳이 새 단계의 빛이어야 하는데,
  // 키프레임을 비운 양끝은 CSS가 정한 지금 값을 알아서 따라간다. box-shadow만 건드려 카드의 다른 움직임(scale, opacity, transform)과 겹치지 않는다.
  // 화면 폭 조건은 부르는 쪽이 정하고(피드는 휴대폰 폭, 모달은 769px), 동작 줄이기(reduced motion) 설정은 여기서 한 번만 본다
  function flashLike(starBtn, frameEl) {
    if (REDUCED_MOTION.matches) return;

    const prev = flashing.get(frameEl);
    if (prev) prev.cancel();
    const run = frameEl.animate([{ boxShadow: 'var(--star-glow-flash)', offset: 0.2 }], { duration: FLASH_MS, easing: 'ease-out' });
    flashing.set(frameEl, run);
    run.onfinish = run.oncancel = () => { if (flashing.get(frameEl) === run) flashing.delete(frameEl); };

    const r = starBtn.getBoundingClientRect();
    const halo = document.createElement('i');
    halo.className = 'like-flash-halo';
    halo.style.left = (r.left + r.width / 2) + 'px';
    halo.style.top = (r.top + r.height / 2) + 'px';
    document.body.appendChild(halo);
    const spread = halo.animate([
      { transform: 'scale(0.4)', opacity: 0.9 },
      { transform: 'scale(3)', opacity: 0 }
    ], { duration: FLASH_MS, easing: 'ease-out' });
    spread.onfinish = spread.oncancel = () => halo.remove();
  }

  function initPostCards(root) {
    root.querySelectorAll('.post-summary').forEach(card => {
      setCardLikeCount(card, parseInt(card.querySelector('.feed-like-count').textContent));
    });

    root.querySelectorAll('.post-time').forEach(el => {
      el.textContent = timeAgo(el.getAttribute('data-time'));
    });

    // 피드 별 클릭 → 좋아요 토글 (모달 안 열림)
    root.querySelectorAll('.feed-like-btn').forEach(btn => {
      btn.addEventListener('click', async (e) => {
        e.stopPropagation();
        const postId = btn.getAttribute('data-post-id');
        try {
          const response = await requestLike('/api/posts/' + postId + '/like', btn);
          if (!response.ok) {
            showToggleFailure(response, '좋아요 처리에 실패했습니다.');
            return;
          }
          const data = await response.json();
          const card = btn.closest('.post-summary');
          // 연달아 누르면 같은 응답이 또 오므로, 효과는 상태가 바뀔 때만 낸다
          const changed = btn.classList.contains('liked') !== data.liked;
          setPostLiked(postId, data.liked);
          // 단계를 먼저 갱신한 뒤라 돌아오는 밝기가 새 단계의 빛이다. 휴대폰 폭에는 효과가 없다
          if (changed && data.liked && window.innerWidth > window.PHONE_MAX) flashLike(btn, card.querySelector(':scope > .post-card'));
        } catch (err) { console.error(err); showToast('좋아요 처리 중 오류가 발생했습니다.', 'error'); }
      });
    });

    // 저장 버튼 (모달 안 열림)
    root.querySelectorAll('.bookmark-btn').forEach(btn => {
      btn.addEventListener('click', (e) => {
        e.stopPropagation();
        toggleBookmark(btn);
      });
    });

    // 피드 닉네임 클릭 → 프로필 (모달 안 열림)
    root.querySelectorAll('.post-summary .post-author-name').forEach(el => {
      el.addEventListener('click', (e) => {
        e.stopPropagation();
        const authorId = el.getAttribute('data-author-id');
        if (authorId) window.location.href = '/profile/' + authorId;
      });
    });

    // 글 내용의 #태그를 링크로
    if (window.linkifyHashtags) window.linkifyHashtags(root);
    if (window.linkifyMentions) window.linkifyMentions(root);
  }

  window.starLevel = starLevel;
  window.initPostCards = initPostCards;
  window.setPostLiked = setPostLiked;
  window.flashLike = flashLike;
  window.requestLike = requestLike;
  window.toggleBookmark = toggleBookmark;
})();
