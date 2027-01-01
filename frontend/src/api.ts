import { QueryClient, useQuery } from '@tanstack/react-query';

interface ErrorBody {
  message?: string;
  field?: string;
  withdrawalPending?: boolean;
}

interface Me {
  id: number;
  username: string;
  role: string;
  /** 회원탈퇴 확인창에 보이는 유예 일수 */
  withdrawalGraceDays: number;
}

interface SignUpRules {
  username: UsernameRule & { hint: string };
  passwordConditions: { label: string; regex: string }[];
}

/** 서버가 JSON으로 거절한 응답. 연결 실패나 JSON이 아닌 응답은 이 오류가 아니다 */
export class ApiError extends Error {
  constructor(readonly status: number, readonly data: ErrorBody) {
    super(data.message);
  }
}

/** DM API는 request에 dmFetch를 넘긴다 */
export async function api<T>(url: string, init?: RequestInit,
  request: (url: string, init?: RequestInit) => Promise<Response> = fetch): Promise<T> {
  const response = await request(url, init);
  const data = await response.json();
  if (!response.ok) throw new ApiError(response.status, data);
  return data;
}

/** 전송이 실패했을 때 화면에 보일 문구 */
export function errorMessage(error: Error, failMessage: string, networkMessage: string) {
  if (error instanceof ApiError) return error.data.message || failMessage;
  console.error('요청 실패:', error);
  return networkMessage;
}

export function createQueryClient() {
  // 기본값은 오프라인이면 요청을 미뤄 화면에 아무 안내도 안 뜬다. 바로 보내서 실패하게 한다
  return new QueryClient({
    defaultOptions: {
      queries: { networkMode: 'always', retry: false, staleTime: Infinity },
      mutations: { networkMode: 'always' },
    },
  });
}

/** 로그인한 회원. 비로그인이면 null이고, 확인에 실패해도 로그인 화면은 써야 해서 null로 본다 */
export function useMe() {
  return useQuery({
    queryKey: ['me'],
    queryFn: async () => {
      try {
        return await api<Me>('/api/users/me');
      } catch (error) {
        if (!(error instanceof ApiError && error.status === 401)) console.error('내 정보 확인 실패:', error);
        return null;
      }
    },
  });
}

/** 규칙이 아직 없을 때 보일 문구 */
export function rulesStatusText(name: '가입 규칙' | '비밀번호 규칙', failed: boolean) {
  return failed ? `${name}을 불러오지 못했습니다. 새로고침해 주세요.` : `${name}을 불러오는 중입니다.`;
}

export function useSignUpRules() {
  return useQuery({ queryKey: ['signup-rules'], queryFn: () => api<SignUpRules>('/api/users/signup-rules') });
}
