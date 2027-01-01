import react from '@vitejs/plugin-react';
import { defineConfig } from 'vitest/config';
import { ROUTES } from './src/routes.ts';

const { chat, ...exact } = ROUTES;
const exactPaths = Object.values(exact).join('|');
const target = process.env.DEV_PROXY_TARGET ?? 'http://localhost:8000';

export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    strictPort: true,
    // 스타일과 공용 스크립트는 본 앱의 static에 있는 파일을 그대로 import한다
    fs: { allow: ['.', '../sns-app/src/main/resources/static'] },
    proxy: {
      // WebSocket은 본 앱의 /ws만 넘긴다. 아래 항목까지 넘기면 /에 붙는 Vite의 HMR 소켓이 앞단으로도 가서 깨진다
      '^/ws(?:\\?|$)': { target, ws: true },
      // React 화면과 Vite가 주는 파일만 여기서 내보내고 나머지는 모두 앞단으로 넘긴다
      [`^(?!(?:${exactPaths})(?:\\?|$)|${chat}(?:/|\\?|$)|/@|/src/|/node_modules/)`]: { target },
    },
  },
  test: { environment: 'jsdom' },
});
