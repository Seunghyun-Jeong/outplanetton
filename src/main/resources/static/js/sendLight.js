// 메시지를 보내면 입력칸에서 빛 점이 날아가 말풍선 자리에서 펼쳐지는 효과 (채팅방, 641px 이상)
(function () {
  'use strict';

  const FLY_MS = 480;
  const OPEN_MS = 620;
  const PATH_STEPS = 12;
  const REDUCED_MOTION = window.matchMedia('(prefers-reduced-motion: reduce)');

  /**
   * msgEl은 이미 제자리에 있는 메시지 요소다. 숨기는 것도 애니메이션(fill: backwards)으로만 해서,
   * 애니메이션이 취소되거나 말풍선이 교체돼도 안 보이는 채로 남지 않는다.
   */
  window.sendLight = function (inputEl, msgEl) {
    if (REDUCED_MOTION.matches || window.matchMedia(`(max-width: ${window.PHONE_MAX}px)`).matches) return;

    const bubble = msgEl.querySelector('.chat-bubble');
    const from = inputEl.getBoundingClientRect();
    const to = bubble.getBoundingClientRect();
    const x0 = from.left + from.width / 2;
    const y0 = from.top + from.height / 2;
    const dx = to.left + to.width / 2 - x0;
    const dy = to.top + to.height / 2 - y0;

    const spark = window.makeFeedStar('4');
    spark.classList.add('chat-send-spark');
    spark.style.left = x0 + 'px';
    spark.style.top = y0 + 'px';
    document.body.appendChild(spark);

    // 살짝 휘어 오르도록 제어점을 출발점 쪽 위에 둔 2차 곡선
    const path = [];
    for (let i = 0; i <= PATH_STEPS; i++) {
      const t = i / PATH_STEPS;
      const x = 2 * (1 - t) * t * dx * 0.2 + t * t * dx;
      const y = 2 * (1 - t) * t * dy * 0.8 + t * t * dy;
      path.push({ transform: `translate(${x}px, ${y}px) scale(2)` });
    }
    const flight = spark.animate(path, { duration: FLY_MS, easing: 'ease-in-out' });
    flight.onfinish = flight.oncancel = () => spark.remove();

    const timing = { delay: FLY_MS, duration: OPEN_MS, easing: 'cubic-bezier(0.22, 1, 0.36, 1)', fill: 'backwards' };
    msgEl.animate([{ opacity: 0 }, { opacity: 1, offset: 0.3 }, { opacity: 1 }], timing);
    bubble.animate([
      { transform: 'scale(0.05)', boxShadow: 'var(--star-glow-small)' },
      { boxShadow: 'var(--star-glow-small)', offset: 0.6 },
      { transform: 'scale(1)' }
    ], timing);
  };
})();
