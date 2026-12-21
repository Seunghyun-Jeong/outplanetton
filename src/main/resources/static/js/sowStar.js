// 올리기 화면에서 업로드 버튼을 누르는 순간의 효과: 사진이 빛 가루로 흩어져 위로 올라가고, 한 점에 모여 별이 된다.
// 업로드 요청과 같이 시작해서 기다림이 늘지 않는다. 실패하면 reverse()로 가루가 사진 자리로 돌아온다.
// 가루와 별은 position: fixed 층에서 움직이고 움직이는 것은 transform과 opacity뿐이라 화면의 다른 요소는 흔들리지 않는다.
// 레이아웃은 시작할 때 한 번만 읽는다.
(function () {
  'use strict';

  const DURATION = 1200;
  const DUST_COUNT = 30;
  // 별이 앉을 자리: 화면 가로 가운데, 세로 위에서 이 비율
  const TARGET_Y_RATIO = 0.2;

  // 효과를 켜지 않으면 null을 돌려준다. 호출한 쪽은 효과 없이 업로드만 한다.
  // 켜면 { done, reverse }를 돌려준다. done은 효과가 끝나면 resolve되는 Promise,
  // reverse()는 효과를 거꾸로 되돌리고 끝나면 resolve되는 Promise다.
  window.sowStar = function (photo) {
    if (typeof window.PHONE_MAX !== 'number') {
      throw new Error('window.PHONE_MAX가 없습니다. header.js가 먼저 실려야 합니다.');
    }
    if (typeof Element.prototype.animate !== 'function'
        || window.matchMedia('(prefers-reduced-motion: reduce)').matches
        || window.matchMedia(`(max-width: ${window.PHONE_MAX}px)`).matches) {
      return null;
    }

    const rect = photo.getBoundingClientRect();
    const targetX = window.innerWidth / 2;
    const targetY = window.innerHeight * TARGET_Y_RATIO;

    const layer = document.createElement('div');
    layer.className = 'sow-layer';
    const anims = [];

    for (let i = 0; i < DUST_COUNT; i++) {
      const dust = document.createElement('span');
      dust.className = 'sow-dust';
      layer.appendChild(dust);

      const fromX = rect.left + Math.random() * rect.width;
      const fromY = rect.top + Math.random() * rect.height;
      // 먼저 위로 흩어졌다가 한 점으로 모인다
      const scatterX = fromX + (Math.random() - 0.5) * 160;
      const scatterY = fromY - 60 - Math.random() * 140;
      anims.push(dust.animate([
        { transform: `translate(${fromX}px, ${fromY}px) scale(1)`, opacity: 0, offset: 0, easing: 'ease-out' },
        { transform: `translate(${scatterX}px, ${scatterY}px) scale(1)`, opacity: 1, offset: 0.45, easing: 'ease-in' },
        { transform: `translate(${targetX}px, ${targetY}px) scale(0.5)`, opacity: 1, offset: 0.8 },
        { transform: `translate(${targetX}px, ${targetY}px) scale(0.5)`, opacity: 0, offset: 1 }
      ], { duration: DURATION, fill: 'both' }));
    }

    // 피드의 별과 같은 모양(.feed-star). 마지막 키프레임에 opacity를 적지 않아 단계 1의 원래 밝기로 남는다
    const star = document.createElement('div');
    star.className = 'feed-star';
    star.dataset.starLevel = '1';
    star.style.left = targetX + 'px';
    star.style.top = targetY + 'px';
    layer.appendChild(star);
    anims.push(star.animate([
      { transform: 'scale(0.2)', opacity: 0, offset: 0 },
      { transform: 'scale(0.2)', opacity: 0, offset: 0.7 },
      { transform: 'scale(2.4)', opacity: 1, offset: 0.85 },
      { transform: 'scale(1)', offset: 1 }
    ], { duration: DURATION, fill: 'both' }));

    anims.push(photo.animate([{ opacity: 1 }, { opacity: 0 }],
      { duration: DURATION * 0.35, fill: 'both' }));

    document.body.appendChild(layer);

    return {
      done: Promise.all(anims.map(a => a.finished)).then(() => undefined),
      reverse() {
        anims.forEach(a => a.reverse());
        return Promise.all(anims.map(a => a.finished)).then(() => {
          // fill: 'both'가 사진에 남기는 opacity를 걷어 원래 상태로 돌린다
          anims.forEach(a => a.cancel());
          layer.remove();
        });
      }
    };
  };
})();
