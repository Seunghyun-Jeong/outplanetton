// 메인 피드 카드가 헤더 밑으로 절반쯤 들어가면 보이던 자리에서 작아져 별 크기가 되고, 그 점에서 유성이 되어
// 포물선으로 날아가 피드 바깥 좌우 하늘의 별자리 빈자리 하나에 앉아 별이 된다. 도착하면 별이 생겨 반짝이고 그대로 남는다.
// 하늘에는 처음에 별자리가 없다. 카드가 날아갈 때마다 지금 화면에 보이는 하늘에서 빈자리를 하나 골라 채우므로
// 왼쪽 카시오페아, 오른쪽 북두칠성처럼 여러 별자리가 섞여 차오른다. 이웃한 두 자리에 별이 모두 앉으면 그 사이에 선이 생긴다.
// 위로 되돌려 그 카드 자리가 다시 보이면 별은 선과 함께 꺼지고 자리가 비며, 유성이 별에서 카드 자리로 거꾸로 날아와
// 닿은 점에서 카드가 다시 커져 제자리로 돌아온다.
//
// 별자리 하늘은 화면에 고정한 층이고, 스크롤한 양의 SKY_RATIO만큼만 위로 올라간다(시차 스크롤).
// 피드와 같은 속도로 올라가면 카드 한 장(600px 안팎)이 지나가는 사이에 틀이 화면 위로 사라져서 틀마다 별이 하나씩만 앉았다.
// 느리게 올라가면 틀 하나가 카드 대여섯 장을 넘기는 동안 화면에 머물러 채워지고, 다 채워진 별자리는 천천히 위로 올라가 사라진다.
// 틀과 별과 선의 좌표는 하늘 좌표다. 화면 y = 하늘 y - scrollY * SKY_RATIO.
// 유성은 화면 좌표로 날리고, 날아가는 동안 스크롤한 만큼 도착점을 맞춘다(flyMeteor).
// 별자리는 이번 페이지 보기 안에서만 정한다(새로고침하면 처음부터). 저장하지 않는다.
//
// 스크롤에 묶지 않고 시간으로 재생한다(Web Animations API). 날아가는 빠르기와 곡선은 스크롤 속도와 상관없이 늘 같다.
// 움직이는 것은 transform과 opacity뿐이고 카드 자리(레이아웃)는 그대로다.
// 언제 날리고 돌려놓을지는 IntersectionObserver가 넘겨주는 위치로 정해서 스크롤 중에 레이아웃을 읽지 않는다.
// 레이아웃은 카드가 작아지기 시작할 때, 별 크기가 되어 유성이 나갈 때, 되돌릴 때, 창 크기가 바뀔 때만 읽는다.
//
// 움직이는 것은 안쪽 .post-card이고, 관찰하는 것은 제자리에 있는 바깥 .post-summary다.
// IntersectionObserver는 transform까지 반영한 위치를 넘겨주므로, 움직이는 카드를 관찰하면 날아가는 동안의 값은
// 카드 자리가 아니라 옮겨진 모습 기준이 된다. 둘을 나눠서 날아가는 도중에도 자리가 얼마나 보이는지 알고,
// 그 자리에서 거꾸로 되돌린다(reverse).
(function () {
  'use strict';

  // 휴대폰: 카드를 한 줄로 쌓고 별도 카드 효과도 없다. 폭 기준은 breakpoints.js의 window.PHONE_MAX
  const PHONE_MAX = window.PHONE_MAX;
  if (typeof PHONE_MAX !== 'number') {
    throw new Error('window.PHONE_MAX가 없습니다. breakpoints.js가 먼저 실려야 합니다.');
  }

  // 별자리 틀. 점은 [가로, 세로]를 틀 상자 안 0~1로 정규화한 좌표이고, 선은 점 번호 쌍이다. aspect는 상자의 가로/세로 비율.
  // 실제 별자리를 알아볼 만큼만 단순하게 옮긴 모양이다(밝은 별 위주로 별 수를 줄이고 위치는 눈대중으로 맞춤. 천문 좌표가 아니다).
  const CONSTELLATIONS = [
    { name: '카시오페아', aspect: 2.2,
      points: [[0, 0.25], [0.22, 0.85], [0.5, 0.45], [0.76, 0.9], [1, 0.2]],
      lines: [[0, 1], [1, 2], [2, 3], [3, 4]] },
    { name: '북두칠성', aspect: 1.7,
      points: [[0, 0.15], [0.2, 0.28], [0.38, 0.38], [0.55, 0.52], [0.58, 0.92], [1, 0.85], [1, 0.4]],
      lines: [[0, 1], [1, 2], [2, 3], [3, 4], [4, 5], [5, 6], [6, 3]] },
    { name: '오리온', aspect: 0.75,
      points: [[0.2, 0], [0.8, 0.05], [0.35, 0.52], [0.5, 0.5], [0.65, 0.48], [0.3, 1], [0.8, 0.95]],
      lines: [[0, 2], [1, 4], [2, 3], [3, 4], [2, 5], [4, 6]] },
    { name: '백조자리', aspect: 1.1,
      points: [[0.5, 0], [0.5, 0.45], [0.5, 1], [0, 0.35], [1, 0.4]],
      lines: [[0, 1], [1, 2], [3, 1], [1, 4]] },
    { name: '거문고자리', aspect: 0.75,
      points: [[0.4, 0], [0.2, 0.4], [0.6, 0.45], [0.15, 1], [0.55, 1]],
      lines: [[0, 1], [0, 2], [1, 2], [1, 3], [2, 4], [3, 4]] }
  ];

  // 하늘이 스크롤을 따라 올라가는 비율. 카드 한 장을 600px, 별자리 하나를 별 5~7개로 보고 정했다.
  // 하늘은 카드 한 장마다 600 * 1/8 = 75px 올라간다. 틀 상자 높이는 100~300px(아래 boxOf), 보이는 하늘은 800px 화면에서
  // 약 700px이라, 틀이 보이는 하늘 맨 아래에 놓여 통째로 보이는 동안 (700 - 200) / 75 = 약 6.7장을 받을 수 있다.
  // 이보다 크면(피드에 가까우면) 틀이 일찍 사라져 별 하나짜리 틀이 되고, 작으면 하늘이 거의 멈춰 보여 시차가 느껴지지 않는다.
  // 배경 별(starfield.js)과 다른 층이라 값이 다르다. 배경 별은 스크롤한 양을 누적하고 이 층은 스크롤 위치를 그대로 따른다
  const SKY_RATIO = 1 / 8;

  // 별자리 상자 크기. 한 별자리가 한눈에 들어와야 완성된 모양이 보이므로 높이는 헤더 밑 보이는 높이의 이만큼 이하,
  // 폭은 하늘 폭 안에서 MAX_BOX_W 이하로 줄인다. 하늘 폭은 카드 가장자리에서 SKY_GAP, 화면 가장자리에서 SKY_EDGE를 띄운 나머지다.
  // 두 값은 하늘 폭에서 빼므로 별 빛이 번지는 몫(최대 약 28px)이 화면 가장자리에 잘리지 않도록 잡았다
  // (clientWidth가 세로 스크롤바를 이미 뺀다)
  const BOX_MAX_SHARE = 0.65;
  const MAX_BOX_W = 220;
  const SKY_GAP = 16;
  const SKY_EDGE = 16;
  // 하늘이 이보다 좁으면(화면 폭이 카드 폭 + 2 × (이 값 + SKY_GAP + SKY_EDGE)보다 좁으면) 별자리 모양이 알아보기 어려워지고
  // 별 크기(최대 16px)끼리 겹쳐서, 휴대폰처럼 효과를 켜지 않는다. 화면을 못 보고 정한 값이다
  const MIN_SKY_W = 80;
  // 새 별자리를 놓을 자리를 찾는 시도 수. 다 실패하면(빈 곳이 없으면) 마지막 시도 자리에 겹쳐 놓는다
  const PLACE_TRIES = 24;
  // 새 별자리를 보이는 하늘 위아래 가장자리에서 띄우는 몫
  const SKY_PAD_Y = 24;
  // 새 틀은 놓을 수 있는 높이 중 아래쪽 이만큼에만 놓는다. 하늘이 위로 올라가므로 아래에 놓을수록 오래 보여서 별을 더 받는다
  const PLACE_LOWER_SHARE = 1 / 3;

  // 보일 수 있는 높이 중 이만큼 아래로만 남으면 날린다(캡션은 이미 지나간 뒤다).
  // 돌아올 때는 조금 더 보여야 돌아오게 해서, 경계에서 스크롤이 떨려도 날아갔다 돌아왔다 하지 않는다.
  const THROW_BELOW = 0.5;
  const RETURN_FROM = 0.6;

  // 헤더 밑에 보이는 부분의 한가운데에서 카드 크기부터 별 크기(폭 STAR_PX)까지 한 번에 작아지고,
  // 그 점에서 유성이 나간다. 4분의 1에서 멈칫했다가 사라지면 어느 크기에서 갑자기 별로 바뀌는 것처럼 보였다(유저 확인).
  // 크기는 같은 시간마다 같은 비율로 준다(600px → 6px이면 100분의 1을 고르게 나눠 곱한다). 크기를 고르게 빼면
  // 처음에는 빠르고 작아질수록 거의 멈춘 것처럼 보이는데, 비율로 줄이면 처음부터 끝까지 같은 빠르기로 작아져 보인다.
  // 투명도는 끝까지 1이라 사라지지 않고 별 크기가 된 순간 유성 머리(3px)가 그 자리를 이어받는다
  const STAR_PX = 6;
  const THROW_MS = 560;
  const THROW_EASE = 'cubic-bezier(0.45, 0, 0.55, 1)';
  // 비율로 줄이는 곡선을 이만큼 잘라 키프레임으로 찍는다(약 0.04초 간격)
  const SHRINK_STEPS = 14;

  // 유성이 날아가는 포물선. 도착점이 피드 바깥 보이는 하늘 안이라 헤더 뒤까지 솟을 까닭이 없다. 꼭대기는
  // 출발점과 도착점 중 높은 쪽보다 가로 거리의 ARC_LIFT배만큼 위다. 가로 거리에 비례시킨 이유는 먼 별일수록
  // 곡선이 눈에 띄게 휘고 가까운 별은 낮게 지나가게 하려는 것이다. 데스크톱에서 가로 거리가 250~720px이라
  // 꼭대기는 50~145px쯤 올라가 "위로 살짝 휘었다가 내려앉는" 정도다(화면을 못 보고 정한 값).
  // 앞부분은 빠르고 끝은 천천히 내려앉는다
  const ARC_LIFT = 0.2;
  const ARC_MS = 1000;
  const ARC_EASE = 'cubic-bezier(0.25, 0.1, 0.35, 1)';
  // 포물선을 이만큼 잘라 키프레임으로 찍는다. 꼬리 방향도 점마다 맞춘다(약 0.04초 간격)
  const ARC_STEPS = 24;

  // 별이 도착해 한 번 반짝이는 시간. 별마다 밝기가 달라서 값을 정하지 않고 지금 모습에서 커졌다 밝아졌다 돌아온다
  const FLASH_MS = 700;

  // 되돌릴 때는 유성이 별에서 카드 자리로 날아오고, 닿는 순간 그 점에서 카드가 커져 아주 조금 지나쳤다가 제자리에 앉는다
  const RETURN_MS = 700;
  const RETURN_EASE = 'cubic-bezier(0.4, 0, 0.6, 1)';
  const GROW_MS = 480;
  const GROW_EASE = 'cubic-bezier(0.2, 0.85, 0.3, 1.04)';

  function cssPx(el, name) {
    return parseFloat(getComputedStyle(el).getPropertyValue(name)) || 0;
  }

  function rand(min, max) {
    return min + Math.random() * (max - min);
  }

  // 카드 자리 상자의 가로 가운데와 윗변에서 dy 내려온 점(화면 좌표)
  function screenCenter(rect, dy) {
    return { x: rect.left + rect.width / 2, y: rect.top + dy };
  }

  // 하늘이 지금 위로 올라간 양
  function skyShift() {
    return window.scrollY * SKY_RATIO;
  }

  function skyToScreen(p) {
    return { x: p.x, y: p.y - skyShift() };
  }

  // from에서 to로 가는 포물선. 가로는 시간에 고르게 가고 세로는 2차식이라 던진 물체처럼 꼭대기에서 느려진다.
  // 꼭대기 시점은 오르는 높이와 내리는 높이의 제곱근 비로 정해서 하나의 포물선이 된다(꼭대기에서 꺾이지 않는다).
  // from과 to를 바꿔도 같은 곡선이라 되돌아오는 길이 가는 길과 같다
  function arcPoints(from, to) {
    const apexY = Math.min(from.y, to.y) - Math.abs(to.x - from.x) * ARC_LIFT;
    const up = from.y - apexY;
    const down = to.y - apexY;
    const ta = Math.sqrt(up) / (Math.sqrt(up) + Math.sqrt(down));
    const k = up / (ta * ta);
    const points = [];
    for (let i = 0; i <= ARC_STEPS; i++) {
      const t = i / ARC_STEPS;
      points.push({ t, x: from.x + (to.x - from.x) * t, y: apexY + k * (t - ta) * (t - ta) });
    }
    return points;
  }

  window.cardsToStars = function (container) {
    // 카드 폭은 CSS 변수가 주인이고 여기서는 읽기만 한다. 하늘 폭 계산이 이 값 하나만 읽는다
    const wrap = container.closest('.constellation-wrap');
    if (!wrap) throw new Error('피드 상자가 .constellation-wrap 안에 있어야 합니다');
    const cardWidth = cssPx(wrap, '--card-width');

    // 움직임을 줄여 둔 사용자와 휴대폰 폭, 별자리를 놓기엔 하늘이 좁은 폭에는 켜지 않는다. 켜지 않으면 카드는 평소처럼 스크롤된다
    const reduce = window.matchMedia('(prefers-reduced-motion: reduce)');
    const narrow = window.matchMedia(`(max-width: ${Math.max(PHONE_MAX, cardWidth + 2 * (MIN_SKY_W + SKY_GAP + SKY_EDGE))}px)`);
    if (reduce.matches || narrow.matches || !Element.prototype.animate) return { pause() {}, resume() {} };

    // 헤더 아랫선. CSS 변수가 주인이고 여기서는 읽기만 한다
    const root = document.documentElement;
    const headerLine = cssPx(root, '--header-gap') + cssPx(root, '--header-height');

    // 카드(바깥 상자) → { body, state, anchor, anim, meteor, flash, slot }
    // state는 가는 방향이다. here(제자리) → throwing(작아지는 중) → gone(날아감) → returning(돌아오는 중) → here.
    // 도중에 방향을 바꾸면 throwing과 returning이 서로 바뀐다.
    // slot은 gone이 된 순간 잡은 별자리 자리다(유성이 날아가는 동안에도 다른 카드가 못 고르게 미리 잡는다)
    const cards = new WeakMap();
    let layer = null;
    // 다른 탭을 보는 동안. 숨은 상자의 카드는 화면 좌표가 0이라 관찰하지 않고 하늘도 숨긴다
    let paused = false;
    let stopped = false;

    // 별자리 틀들. 틀 하나 = { def, side(-1 왼쪽, 1 오른쪽), fx(하늘 안 가로 위치 0~1), y(하늘 좌표), box, slots, lines }
    const frames = [];
    let sky = null;
    let skyLines = null;

    function track(card) {
      if (cards.has(card)) return;
      // 움직이는 쪽은 안쪽 카드다. 없으면 card 조각이 바뀐 것이므로 넘어가지 않고 여기서 드러낸다
      const body = card.querySelector(':scope > .post-card');
      if (!body) throw new Error('.post-summary 안에 .post-card가 없습니다');
      cards.set(card, { body, state: 'here', anchor: 0, anim: null, meteor: null, flash: null, slot: null });
      if (!paused) observer.observe(card);
    }

    // 하늘 층을 스크롤한 양의 SKY_RATIO만큼 올린다. 움직이는 것은 transform뿐이라 스크롤 중에 레이아웃을 읽지 않는다
    function applyShift() {
      if (sky) sky.style.transform = `translate3d(0, ${-skyShift()}px, 0)`;
    }

    let shiftQueued = false;
    function queueShift() {
      if (shiftQueued) return;
      shiftQueued = true;
      requestAnimationFrame(() => {
        shiftQueued = false;
        applyShift();
      });
    }
    window.addEventListener('scroll', queueShift, { passive: true });

    // 별과 선을 두는 화면 고정 층(style.css)
    function skyLayer() {
      if (!sky || !sky.isConnected) {
        sky = document.createElement('div');
        sky.className = 'constellation-sky';
        sky.setAttribute('aria-hidden', 'true');
        skyLines = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
        sky.appendChild(skyLines);
        document.body.appendChild(sky);
        applyShift();
      }
      return sky;
    }

    // 틀 상자의 하늘 좌표와 크기. 하늘 폭 안에서 MAX_BOX_W 이하, 높이는 보이는 높이의 BOX_MAX_SHARE 이하로 줄인다.
    // 창 폭이 바뀔 때마다 이 식으로 다시 구한다(틀에 저장하는 것은 쪽, 하늘 안 가로 위치 비율, 세로 위치뿐이다).
    // 폭이 바뀌면 틀을 새로 놓는 대신 다시 계산하는 쪽을 골랐다. 이미 앉은 별이 그대로 있고 코드가 짧다
    function boxOf(frame) {
      const view = document.documentElement.clientWidth;
      const skyWidth = (view - cardWidth) / 2 - SKY_GAP - SKY_EDGE;
      const visible = window.innerHeight - headerLine;
      const w = Math.min(skyWidth, MAX_BOX_W, visible * BOX_MAX_SHARE * frame.def.aspect);
      const left = frame.side < 0 ? SKY_EDGE : view - SKY_EDGE - skyWidth;
      return { x: left + frame.fx * (skyWidth - w), y: frame.y, w, h: w / frame.def.aspect };
    }

    function slotPoint(slot) {
      const { box, def } = slot.frame;
      const [px, py] = def.points[slot.index];
      return { x: box.x + px * box.w, y: box.y + py * box.h };
    }

    // 틀의 별과 선을 지금 상자 기준으로 놓는다. 선은 양 끝 자리에 별이 모두 있을 때만 보인다
    function layoutFrame(frame) {
      frame.box = boxOf(frame);
      frame.slots.forEach(slot => {
        if (!slot.star) return;
        const p = slotPoint(slot);
        slot.star.style.left = `${p.x}px`;
        slot.star.style.top = `${p.y}px`;
      });
      frame.lines.forEach(line => {
        const a = slotPoint(frame.slots[line.a]);
        const b = slotPoint(frame.slots[line.b]);
        line.el.setAttribute('x1', a.x);
        line.el.setAttribute('y1', a.y);
        line.el.setAttribute('x2', b.x);
        line.el.setAttribute('y2', b.y);
        line.el.classList.toggle('on', Boolean(frame.slots[line.a].star && frame.slots[line.b].star));
      });
      fitSkyLines(frame);
    }

    // 선 SVG가 모든 틀의 아래끝까지 덮게 높이를 맞춘다. 높이가 0이면 overflow: visible이어도 Chrome이 선을 칠하지 않는다.
    // 하늘은 스크롤하면서 위로 올라가고 새 틀은 점점 큰 하늘 y에 놓이므로(최대 스크롤 * SKY_RATIO + 화면 높이) 고정 높이로는
    // 못 덮는다. 틀을 놓거나 다시 계산할 때마다 아래끝에 맞춰 늘린다. 틀이 아래끝보다 위에 있는 부분은 위로 올라가 안 보여도 그대로 둔다
    // 지금 놓는 틀은 아직 frames에 없어서 따로 받는다
    function fitSkyLines(placing) {
      const bottom = Math.max(...[...frames, placing].map(f => f.box.y + f.box.h));
      skyLines.setAttribute('height', Math.ceil(bottom + SKY_PAD_Y));
    }

    // 지금 보이는 하늘(헤더 밑)에 새 틀 하나를 놓는다. 같은 쪽 틀과 세로로 겹치지 않는 자리를 PLACE_TRIES번 찾아보고,
    // 빈 곳이 없으면 마지막 자리에 겹쳐 놓는다. 별 하나를 못 앉히는 것보다 겹치는 편이 낫다
    function placeFrame() {
      skyLayer();
      const def = CONSTELLATIONS[Math.floor(Math.random() * CONSTELLATIONS.length)];
      const frame = { def, side: 1, fx: Math.random(), y: 0, box: null, slots: [], lines: [] };
      def.points.forEach((_, index) => frame.slots.push({ frame, index, card: null, star: null }));
      def.lines.forEach(([a, b]) => {
        const el = document.createElementNS('http://www.w3.org/2000/svg', 'line');
        el.setAttribute('class', 'sky-line');
        skyLines.appendChild(el);
        frame.lines.push({ a, b, el });
      });

      const top = skyShift() + headerLine + SKY_PAD_Y;
      const bottom = skyShift() + window.innerHeight - SKY_PAD_Y;
      for (let i = 0; i < PLACE_TRIES; i++) {
        frame.side = Math.random() < 0.5 ? -1 : 1;
        const h = boxOf(frame).h;
        const lowest = Math.max(top, bottom - h);
        frame.y = rand(lowest - (lowest - top) * PLACE_LOWER_SHARE, lowest);
        const clear = frames.every(f => f.side !== frame.side || f.y + f.box.h + SKY_PAD_Y <= frame.y || frame.y + h + SKY_PAD_Y <= f.y);
        if (clear) break;
      }
      layoutFrame(frame);
      frames.push(frame);
      return frame;
    }

    // 카드가 앉을 빈자리 하나를 잡는다. 지금 화면에 통째로 보이는 틀들의 빈자리 중에서 고르므로 여러 별자리가 섞여 차오른다.
    // 보이는 틀에 빈자리가 없으면 새 틀을 놓고 거기서 고른다. 화면 위로 지나간 틀은 그대로 둔다(스크롤로 사라진다)
    function takeSlot(c) {
      const top = skyShift() + headerLine;
      const bottom = skyShift() + window.innerHeight;
      const open = [];
      frames.forEach(f => {
        if (f.box.y < top || f.box.y + f.box.h > bottom) return;
        f.slots.forEach(slot => { if (!slot.card) open.push(slot); });
      });
      const pool = open.length ? open : placeFrame().slots;
      const free = pool.filter(slot => !slot.card);
      const slot = free[Math.floor(Math.random() * free.length)];
      slot.card = c;
      c.slot = slot;
      return slot;
    }

    // 자리를 비운다. 앉아 있던 별과 그 별에 닿은 선도 같이 꺼진다
    function freeSlot(c) {
      const slot = c.slot;
      if (!slot) return;
      if (slot.star) slot.star.remove();
      slot.star = null;
      slot.card = null;
      c.slot = null;
      layoutFrame(slot.frame);
    }

    // 카드 위, 헤더 아래의 화면 고정 층. 유성이 카드 위를 지나가도 보이게 한다(style.css)
    function meteorLayer() {
      if (!layer || !layer.isConnected) {
        layer = document.createElement('div');
        layer.className = 'meteor-layer';
        layer.setAttribute('aria-hidden', 'true');
        document.body.appendChild(layer);
      }
      return layer;
    }

    // 포물선 위로 유성 하나를 날린다. tail은 꼬리 길이 비율 [처음, 끝]. 빠를 때 길고 느려지면 짧다.
    // 꼬리는 점마다 나아가는 방향으로 돌린다. 각도는 ±180°를 넘을 때 끊기지 않게 이어 붙인다(왼쪽으로 날 때)
    //
    // points는 출발할 때의 화면 좌표다. 날아가는 1초 동안 스크롤하면 도착점(별은 SKY_RATIO배, 카드는 1배)이 화면에서 움직이므로,
    // 스크롤한 양에 endFollow를 곱한 만큼을 날아간 비율만큼 밀어서 닿는 순간 도착점과 맞게 한다. 출발점은 이미 떠난 자리라 두고,
    // 도착점만 맞추면 되어서 길이 휘어 보이지 않고 한 번에 보정한다. 밀기는 meteor에 translate 속성으로 얹어
    // transform 애니메이션과 따로 움직인다
    function flyMeteor(points, { duration, easing, tail, endFollow, onArrive }) {
      const meteor = document.createElement('div');
      meteor.className = 'meteor';
      meteor.innerHTML = '<i class="meteor-tail"></i><i class="meteor-head"></i>';
      meteorLayer().appendChild(meteor);

      const last = points.length - 1;
      let prev = null;
      const angles = points.map((p, i) => {
        const a = points[Math.max(0, i - 1)];
        const b = points[Math.min(last, i + 1)];
        let deg = Math.atan2(b.y - a.y, b.x - a.x) * 180 / Math.PI;
        if (prev !== null) deg += 360 * Math.round((prev - deg) / 360);
        prev = deg;
        return deg;
      });
      const timing = { duration, easing, fill: 'forwards' };
      const move = meteor.animate(points.map(p => ({
        offset: p.t,
        transform: `translate(${p.x}px, ${p.y}px)`
      })), timing);
      meteor.firstChild.animate(points.map((p, i) => ({
        offset: p.t,
        transform: `rotate(${angles[i]}deg) scaleX(${tail[0] + (tail[1] - tail[0]) * p.t})`
      })), timing);

      const startScroll = window.scrollY;
      let stopped = false;
      let frame = 0;
      function follow() {
        const progress = move.effect.getComputedTiming().progress || 0;
        meteor.style.translate = `0 ${-(window.scrollY - startScroll) * endFollow * progress}px`;
        frame = requestAnimationFrame(follow);
      }
      follow();
      move.onfinish = () => {
        cancelAnimationFrame(frame);
        meteor.remove();
        if (!stopped && onArrive) onArrive();
      };
      return {
        cancel() {
          stopped = true;
          cancelAnimationFrame(frame);
          meteor.remove();
        }
      };
    }

    // 카드 움직임 하나를 건다. 끝나면 그때의 state(가던 방향)대로 날아간 채 멈추거나 제자리에 앉는다.
    // fill: 'both'라서 끝난 뒤에도 마지막 모습이 남아 있다가 클래스를 바꾸고 지울 때 사라지고,
    // 기다리는 동안(delay)에는 첫 모습이 걸려 있어 제자리에 카드가 미리 비치지 않는다
    function move(card, c, keyframes, timing) {
      const anim = c.body.animate(keyframes, Object.assign({ fill: 'both' }, timing));
      c.anim = anim;
      anim.onfinish = () => {
        if (c.state === 'throwing') leave(card, c);
        else arrive(c);
      };
    }

    function stopMoving(c) {
      if (c.anim) c.anim.cancel();
      c.anim = null;
    }

    function stopFlash(c) {
      if (c.flash) c.flash.cancel();
      c.flash = null;
    }

    function stopMeteor(c) {
      if (c.meteor) c.meteor.cancel();
      c.meteor = null;
    }

    // 가던 길을 지금 모습에서 거꾸로 간다. 남은 길이 짧으면 그만큼 빨리 끝난다
    function turnBack(c, state) {
      c.state = state;
      c.anim.reverse();
    }

    // 카드가 별 크기까지 작아진 순간. 그 점에서 유성이 나가 미리 잡아 둔 별자리 자리로 내려앉는다.
    // 작아지는 동안 스크롤했을 수 있어 카드의 지금 자리를 한 번 읽는다(효과가 끝날 때 한 번뿐이다)
    function leave(card, c) {
      // 클래스를 먼저 붙이고 애니메이션을 지워야 제자리에 카드가 한 번 비치지 않는다
      card.classList.add('thrown');
      stopMoving(c);
      c.state = 'gone';

      const from = screenCenter(card.getBoundingClientRect(), c.anchor);
      const to = skyToScreen(slotPoint(takeSlot(c)));
      c.meteor = flyMeteor(arcPoints(from, to), {
        duration: ARC_MS, easing: ARC_EASE, tail: [0.8, 0.05], endFollow: SKY_RATIO, onArrive: () => light(card, c)
      });
    }

    // 유성이 자리에 닿았다. 별이 생겨 한 번 반짝이고 그대로 남는다. 별 모양은 이 카드의 좋아요 단계를 지금 옮겨 적는다.
    // CSS 반짝임은 빛무리(::before)만 움직이므로, 여기서는 별 본체의 scale 속성과 opacity, box-shadow를 바꿔도 겹치지 않는다.
    // 앞뒤 키프레임을 비워 두면 별마다 다른 지금 모습(밝기 단계)에서 시작해 거기로 돌아온다
    function light(card, c) {
      c.meteor = null;
      const level = card.dataset.starLevel;
      if (level === undefined) throw new Error('.post-summary에 data-star-level이 없습니다(postCards.js가 정한다)');
      const star = window.makeFeedStar(level);
      skyLayer().appendChild(star);
      c.slot.star = star;
      layoutFrame(c.slot.frame);
      c.flash = star.animate([
        { offset: 0.3, scale: 2.4, opacity: 1, boxShadow: '0 0 18px 5px var(--starlight)' }
      ], { duration: FLASH_MS, easing: 'ease-out' });
    }

    function arrive(c) {
      stopMoving(c);
      c.state = 'here';
    }

    function throwUp(card, c, rect) {
      c.state = 'throwing';
      c.anchor = anchorOf(rect);
      move(card, c, shrinkFrames(c, rect), { duration: THROW_MS, easing: THROW_EASE });
    }

    // 카드 크기(1)에서 별 크기(starScale)까지 같은 비율로 줄어드는 키프레임. 되돌릴 때는 이것을 거꾸로 쓴다
    function shrinkFrames(c, rect) {
      const starScale = Math.min(1, STAR_PX / rect.width);
      const frames = [];
      for (let i = 0; i <= SHRINK_STEPS; i++) {
        const t = i / SHRINK_STEPS;
        frames.push({ offset: t, transform: pose(c, rect, Math.pow(starScale, t)) });
      }
      return frames;
    }

    // 작아지는 기준점. 카드 자리 윗변에서 헤더 밑에 보이는 부분의 한가운데까지의 거리다.
    // 카드 가운데는 헤더 뒤에 있어서 가운데 기준이면 보이던 부분이 줄면서 헤더 뒤로 끌려 들어간다
    function anchorOf(rect) {
      return (Math.max(rect.top, headerLine) + rect.bottom) / 2 - rect.top;
    }

    // 기준점을 고정한 채 scale배 한 모습. transform-origin을 바꾸지 않고 같은 효과의 translate를 더해서,
    // 움직이는 속성은 transform과 opacity뿐이다. 가운데 기준으로 scale(s)하면 기준점은 가운데 쪽으로
    // (1-s)×(기준점-가운데)만큼 끌려오므로 그만큼 되민다. translate와 scale이 같은 비율로 바뀌어서
    // 키프레임 사이에서도 기준점은 움직이지 않는다
    function pose(c, rect, scale) {
      const y = (1 - scale) * (c.anchor - rect.height / 2);
      return `translate(0px, ${y}px) scale(${scale})`;
    }

    function bringBack(card, c, rect) {
      c.state = 'returning';
      stopMeteor(c);
      stopFlash(c);
      c.anchor = anchorOf(rect);

      // 별이 앉아 있으면 별과 선이 꺼지고 유성이 그 자리에서 카드 자리로 날아오며, 닿은 뒤에 카드가 커진다.
      // 유성이 아직 자리에 닿기 전에 되돌린 경우는 앉은 별이 없으니 자리만 비우고 카드만 커진다
      let delay = 0;
      if (c.slot && c.slot.star) {
        const from = skyToScreen(slotPoint(c.slot));
        const to = screenCenter(rect, c.anchor);
        freeSlot(c);
        c.meteor = flyMeteor(arcPoints(from, to), {
          duration: RETURN_MS, easing: RETURN_EASE, tail: [0.15, 0.6], endFollow: 1, onArrive: () => { c.meteor = null; }
        });
        delay = RETURN_MS;
      } else {
        freeSlot(c);
      }

      card.classList.remove('thrown');
      // 별 크기에서 카드 크기까지 같은 길을 거꾸로 커진다. 유성이 닿기 전(delay)에는 별 크기 카드가 미리 보이지 않게
      // 첫 모습만 투명하게 두고, 커지기 시작하면 바로 보인다
      const grow = shrinkFrames(c, rect).reverse().map(f => ({ offset: 1 - f.offset, transform: f.transform, opacity: 1 }));
      grow[0].opacity = 0;
      move(card, c, grow, { duration: GROW_MS, delay, easing: GROW_EASE });
    }

    // 화면 위가 아닌 곳에서 다시 만난 날아간 카드(맨 위로 건너뛰었다가 내려온 경우 등)와
    // 움직임 줄이기를 켠 때는 연출 없이 제자리에 둔다
    function restore(card, c) {
      stopMoving(c);
      stopMeteor(c);
      stopFlash(c);
      freeSlot(c);
      card.classList.remove('thrown');
      c.state = 'here';
    }

    // 0.05 간격으로 알려 달라고 해서, 보이는 몫이 기준을 넘는 순간을 놓치지 않는다.
    // 관찰하는 바깥 상자는 움직이지 않으므로 날아가는 도중의 알림도 카드 자리 기준이다
    const observer = new IntersectionObserver((entries) => {
      for (const entry of entries) {
        const card = entry.target;
        const c = cards.get(card);
        if (!c || !card.isConnected) {
          observer.unobserve(card);
          continue;
        }

        const rect = entry.boundingClientRect;
        const view = entry.rootBounds;

        // 카드 자리가 헤더 밑에 다 들어왔다. 돌아오는 중이면 그대로 둔다
        if (rect.top >= view.top) {
          if (c.state === 'throwing') turnBack(c, 'returning');
          else if (c.state === 'gone') restore(card, c);
          continue;
        }

        // 보일 수 있는 높이(카드가 화면보다 길면 화면 높이) 중 지금 보이는 몫.
        // 그냥 보이는 비율로 재면 화면보다 긴 카드(가로로 눕힌 휴대폰)는 절반을 넘지 못해 돌아오지 못한다
        const shown = entry.intersectionRect.height / Math.min(rect.height, view.height);

        if (c.state === 'here' && shown < THROW_BELOW) {
          throwUp(card, c, rect);
        } else if (c.state === 'throwing' && shown >= RETURN_FROM) {
          turnBack(c, 'returning');
        } else if (c.state === 'gone' && shown >= RETURN_FROM) {
          bringBack(card, c, rect);
        } else if (c.state === 'returning' && shown < THROW_BELOW) {
          turnBack(c, 'throwing');
        }
      }
    }, {
      rootMargin: `-${headerLine}px 0px 0px 0px`,
      threshold: Array.from({ length: 21 }, (_, i) => i / 20)
    });

    // 피드에서 빠진 카드(탭을 바꿔 갈아 끼운 경우)는 날던 유성과 앉은 별까지 거둔다. 주인 없는 별이 하늘에 남지 않게 한다
    function forget(card) {
      observer.unobserve(card);
      const c = cards.get(card);
      if (c) restore(card, c);
    }

    function isCard(node) {
      return node.nodeType === 1 && node.classList.contains('post-summary');
    }

    // 가던 길은 도착한 모습으로 마무리한다. 작아지거나 돌아오던 카드는 제자리에, 날던 유성은 별로 앉힌다
    function settle(card, c) {
      if (c.state === 'throwing' || c.state === 'returning') {
        restore(card, c);
      } else if (c.state === 'gone' && c.meteor) {
        stopMeteor(c);
        light(card, c);
        stopFlash(c);
      }
    }

    function showSky(show) {
      if (sky) sky.hidden = !show;
      if (layer) layer.hidden = !show;
    }

    function pause() {
      if (paused || stopped) return;
      paused = true;
      observer.disconnect();
      container.querySelectorAll('.post-summary').forEach(card => {
        const c = cards.get(card);
        if (c) settle(card, c);
      });
      showSky(false);
    }

    // 보던 스크롤 위치를 되돌린 뒤에 부른다
    function resume() {
      if (!paused || stopped) return;
      paused = false;
      showSky(true);
      applyShift();
      container.querySelectorAll('.post-summary').forEach(card => observer.observe(card));
    }

    container.querySelectorAll('.post-summary').forEach(track);

    // 무한 스크롤로 붙는 묶음과 탭을 바꿔 갈아 끼운 묶음도 같은 상자에 들어온다
    const arrivals = new MutationObserver((records) => {
      for (const record of records) {
        record.addedNodes.forEach(node => { if (isCard(node)) track(node); });
        record.removedNodes.forEach(node => { if (isCard(node)) forget(node); });
      }
    });
    arrivals.observe(container, { childList: true });

    // 창 폭과 높이가 바뀌면 틀 상자 크기와 위치가 달라지므로 다시 놓는다. 읽기는 프레임당 한 번이다
    let relayoutQueued = false;
    function relayout() {
      if (relayoutQueued) return;
      relayoutQueued = true;
      requestAnimationFrame(() => {
        relayoutQueued = false;
        frames.forEach(layoutFrame);
      });
    }
    window.addEventListener('resize', relayout);

    // 보는 도중에 움직임 줄이기를 켜거나 폭이 효과를 켜지 않는 폭으로 좁아지면 바로 멈춘다. 날아가는 중이던 카드와 유성,
    // 앉은 별과 별자리까지 거둔다. 작아지는 중이던 애니메이션을 지우지 않으면 끝날 때 카드를 다시 숨기고 유성을 띄운다.
    // 다시 넓어져도 켜지 않는다(새로고침하면 켜진다). 움직임 줄이기와 같은 방식이다
    function stopAll() {
      stopped = true;
      observer.disconnect();
      arrivals.disconnect();
      container.querySelectorAll('.post-summary').forEach(card => {
        const c = cards.get(card);
        if (c) restore(card, c);
      });
      window.removeEventListener('resize', relayout);
      window.removeEventListener('scroll', queueShift);
      frames.length = 0;
      if (layer) layer.remove();
      if (sky) sky.remove();
    }
    reduce.addEventListener('change', () => { if (reduce.matches) stopAll(); });
    narrow.addEventListener('change', () => { if (narrow.matches) stopAll(); });

    return { pause, resume };
  };
})();
