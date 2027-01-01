// React가 가진 화면 주소. 라우터와 개발 서버의 프록시(vite.config.ts)가 같이 쓴다.
// 화면을 더하면 루트 nginx.conf와 k8s/base/gateway.yaml도 같이 고친다
export const ROUTES = { login: '/login', signup: '/signup', password: '/password' } as const;
