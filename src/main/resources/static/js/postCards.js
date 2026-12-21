(function () {
  // 피드와 프로필의 게시글 카드에 상대 시간, 좋아요, 닉네임 클릭을 연결한다.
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

  // 누른 상태를 카드에 반영한다. 피드의 별 클릭과 상세 모달의 별 클릭이 같이 쓴다
  function setCardLiked(card, liked) {
    const btn = card.querySelector('.feed-like-btn');
    if (btn.classList.contains('liked') === liked) return; // 이미 같은 상태면 숫자를 또 바꾸지 않는다
    btn.classList.toggle('liked', liked);
    const count = parseInt(card.querySelector('.feed-like-count').textContent);
    setCardLikeCount(card, Math.max(0, count + (liked ? 1 : -1)));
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
          const response = await fetch('/api/posts/' + postId + '/like', { method: 'POST', credentials: 'include' });
          if (!response.ok) {
            showToast(response.status === 401 || response.status === 403 ? '로그인이 필요합니다.' : '좋아요 처리에 실패했습니다.', 'error');
            return;
          }
          const data = await response.json();
          setCardLiked(btn.closest('.post-summary'), data.liked);
        } catch (err) { console.error(err); showToast('좋아요 처리 중 오류가 발생했습니다.', 'error'); }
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
  window.setCardLiked = setCardLiked;
})();
