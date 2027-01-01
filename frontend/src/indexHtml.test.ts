import { expect, it } from 'vitest';
import head from '../../sns-app/src/main/resources/templates/fragments/head.html?raw';
import index from '../index.html?raw';

const parse = (html: string) => new DOMParser().parseFromString(html, 'text/html');
const values = (page: Document) => ({
  viewport: page.querySelector('meta[name="viewport"]')?.getAttribute('content'),
  themeColor: page.querySelector('meta[name="theme-color"]')?.getAttribute('content'),
  title: page.title,
});

it('React 화면의 viewport, theme-color, title이 Thymeleaf의 공용 head와 같다', () => {
  const shared = values(parse(head));

  expect(shared.viewport).toBeTruthy();
  expect(values(parse(index))).toEqual(shared);
});
