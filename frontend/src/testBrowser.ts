// jsdom에 없는 브라우저 기능. sendLight.js는 읽히는 순간 matchMedia를 불러서 staticScripts보다 먼저 import한다
window.matchMedia = (query) => {
  const max = /max-width: (\d+)px/.exec(query);
  return { matches: !!max && window.innerWidth <= Number(max[1]) } as MediaQueryList;
};
Element.prototype.animate = () => ({}) as Animation;
Object.defineProperty(HTMLElement.prototype, 'offsetParent', {
  configurable: true,
  get(this: HTMLElement) {
    return this.parentElement;
  },
});
