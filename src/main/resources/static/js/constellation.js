// 메인 피드의 카드마다 별을 달고, 이웃한 별을 선으로 잇는다.
//
// 별과 선은 메인 피드에만 있다. 카드 조각(postCards.html)은 프로필 격자도 쓰므로 거기에는 넣지 않고 여기서 붙인다.
// 별 모양(밝기 단계)은 카드의 data-star-level을 CSS가 읽어 정한다. 단계의 주인은 postCards.js다.
// 위치를 읽는 일은 카드가 늘거나 바뀔 때와 폭이 바뀔 때만 한다. 스크롤 중에는 아무것도 읽지 않는다.
(function () {
  'use strict';

  const SVG_NS = 'http://www.w3.org/2000/svg';
  // style.css의 휴대폰 배치 기준과 같다. 두 곳이 어긋나면 선이 카드를 가로지른다
  const NARROW = '(max-width: 640px)';

  function svg(name, attrs) {
    const el = document.createElementNS(SVG_NS, name);
    Object.entries(attrs).forEach(([key, value]) => el.setAttribute(key, value));
    return el;
  }

  // 시드 난수(mulberry32). 글 id로 정하는 이유: 그릴 때마다 새로 뽑으면 다음 페이지가 붙거나 창 폭이 바뀌어
  // 다시 그릴 때 이미 본 별자리가 바뀐다. id로 정하면 저장할 것이 없고 기기와 서버가 달라도 같은 모양이다.
  function seeded(seed) {
    let state = seed >>> 0;
    return function () {
      state = (state + 0x6D2B79F5) >>> 0;
      let t = Math.imul(state ^ (state >>> 15), state | 1);
      t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
      return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
    };
  }

  // 범위가 뒤집힐 만큼 좁으면 가운데로 둔다
  function clamp(value, lo, hi) {
    return hi < lo ? (lo + hi) / 2 : Math.min(hi, Math.max(lo, value));
  }

  function line(points, branch) {
    const el = svg('polyline', { points: points.map(p => `${p.x},${p.y}`).join(' ') });
    if (branch) el.setAttribute('class', 'branch');
    return el;
  }

  // 흐린 별. 반지름 1.2~1.5
  function dim(p, rng) {
    return svg('circle', { cx: p.x, cy: p.y, r: 1.2 + rng() * 0.3 });
  }

  // 휴대폰에서 카드 옆 빈 여백의 가로 범위. 별이 카드 오른쪽에 있으면 왼쪽 정렬 카드다
  function marginOf(p, width) {
    return p.x > p.right ? [p.right, width] : [0, p.left];
  }

  // 데스크톱: 두 별 사이 직선 위의 고른 간격 지점에서 수직으로 비킨 흐린 별 0~2개를 지나는 꺾은선.
  // 가로는 두 열 사이 빈 곳을 벗어나지 않게 자른다
  function wideLink(a, b, rng, out) {
    const lo = Math.min(a.right, b.right) + 8;
    const hi = Math.max(a.left, b.left) - 8;
    const dx = b.x - a.x;
    const dy = b.y - a.y;
    const len = Math.hypot(dx, dy);
    const path = [a];
    const count = Math.floor(rng() * 3);
    for (let k = 1; k <= count; k++) {
      const t = k / (count + 1) + (rng() - 0.5) * 0.15;
      const off = (rng() * 2 - 1) * 24;
      const p = { x: clamp(a.x + dx * t - dy / len * off, lo, hi), y: a.y + dy * t + dx / len * off };
      path.push(p);
      out.push(dim(p, rng));
    }
    path.push(b);
    out.unshift(line(path));
  }

  // 휴대폰: 카드 a의 여백에서 내려와 두 카드 사이 틈을 비스듬히 건너 카드 b의 여백으로 간다.
  // 여백과 틈에만 점을 두므로 선이 카드 위를 지나지 않는다
  function narrowLink(a, b, width, rng, out) {
    const spot = (p) => {
      const [m0, m1] = marginOf(p, width);
      return clamp((m0 + m1) / 2 + (rng() * 2 - 1) * 7, m0 + 3, m1 - 3);
    };
    const path = [a];
    if (rng() < 0.7) {
      const p = { x: spot(a), y: a.top + (a.bottom - a.top) * (0.55 + rng() * 0.3) };
      path.push(p);
      out.push(dim(p, rng));
    }
    path.push({ x: spot(a), y: a.bottom + 4 + rng() * 4 });
    if (rng() < 0.6) {
      const p = { x: width * (0.25 + rng() * 0.5), y: (a.bottom + b.top) / 2 + (rng() * 2 - 1) * 4 };
      path.push(p);
      out.push(dim(p, rng));
    }
    path.push({ x: spot(b), y: b.top - 4 - rng() * 4 }, b);
    out.unshift(line(path));
  }

  // 별 셋 중 하나꼴로 흐린 별로 짧은 곁가지를 낸다. 끝점은 데스크톱이면 두 열 사이 빈 곳, 휴대폰이면 자기 여백 안으로 자른다
  function branch(p, other, width, isNarrow, out) {
    const rng = seeded(p.id + 0x9E3779B9);
    if (rng() >= 0.35) return;
    const angle = rng() * Math.PI * 2;
    const dist = 18 + rng() * 26;
    const [lo, hi] = isNarrow
      ? marginOf(p, width).map((v, i) => v + (i ? -3 : 3))
      : [Math.min(p.right, other.right) + 8, Math.max(p.left, other.left) - 8];
    const end = { x: clamp(p.x + Math.cos(angle) * dist, lo, hi), y: p.y + Math.sin(angle) * dist };
    out.push(line([p, end], true), dim(end, rng));
  }

  window.feedConstellation = function (container, lines) {
    const narrow = window.matchMedia(NARROW);
    let queued = false;

    function schedule() {
      if (queued) return;
      queued = true;
      requestAnimationFrame(() => { queued = false; draw(); });
    }

    // 카드 폭과 높이가 바뀌면(사진이 늦게 오거나 글꼴이 바뀌면) 별 자리가 움직이므로 카드마다 지켜본다
    const resizes = new ResizeObserver(schedule);

    function starOf(card) {
      let star = card.querySelector(':scope > .feed-star');
      if (!star) {
        star = document.createElement('i');
        star.className = 'feed-star';
        star.setAttribute('aria-hidden', 'true');
        // 별 자리의 흔들림(0~1). 픽셀 범위는 화면 폭별로 CSS가 정한다
        const rng = seeded(Number(card.dataset.postId));
        star.style.setProperty('--jx', rng());
        star.style.setProperty('--jy', rng());
        card.appendChild(star);
      }
      return star;
    }

    function draw() {
      const cards = [...container.querySelectorAll(':scope > .post-summary')];
      const stars = cards.map(starOf);

      // 읽기를 모아서 한 번에 한다. 읽고 쓰기를 섞으면 레이아웃을 여러 번 다시 계산한다
      const origin = lines.getBoundingClientRect();
      const points = cards.map((card, i) => {
        const star = stars[i].getBoundingClientRect();
        const box = card.getBoundingClientRect();
        return {
          id: Number(card.dataset.postId),
          x: star.left + star.width / 2 - origin.left,
          y: star.top + star.height / 2 - origin.top,
          left: box.left - origin.left,
          right: box.right - origin.left,
          top: box.top - origin.top,
          bottom: box.bottom - origin.top
        };
      });

      const isNarrow = narrow.matches;
      const shapes = [];
      for (let i = 0; i + 1 < points.length; i++) {
        const a = points[i];
        const b = points[i + 1];
        const rng = seeded(a.id * 31 + b.id);
        if (isNarrow) narrowLink(a, b, origin.width, rng, shapes);
        else wideLink(a, b, rng, shapes);
      }
      // 이웃 카드(다른 열)가 없으면 열 사이 빈 곳을 알 수 없어 곁가지를 내지 않는다
      points.forEach((p, i) => {
        const other = points[i + 1] || points[i - 1];
        if (other) branch(p, other, origin.width, isNarrow, shapes);
      });
      lines.replaceChildren(...shapes);
    }

    // 무한 스크롤로 붙는 다음 페이지와 탭을 바꿔 갈아 끼운 첫 페이지도 같은 컨테이너에 들어온다
    new MutationObserver((records) => {
      for (const record of records) {
        record.addedNodes.forEach(node => {
          if (node.nodeType === 1 && node.classList.contains('post-summary')) resizes.observe(node);
        });
        record.removedNodes.forEach(node => {
          if (node.nodeType === 1 && node.classList.contains('post-summary')) resizes.unobserve(node);
        });
      }
      schedule();
    }).observe(container, { childList: true });

    container.querySelectorAll(':scope > .post-summary').forEach(card => resizes.observe(card));
    resizes.observe(container);
    narrow.addEventListener('change', schedule);
    schedule();
  };
})();
