// 서버 전용: /api/* 공통 (#482). JSON 응답 · 읽기, DB 설정 확인.
// 비밀번호 · 세션 토큰 · 주소는 응답 오류 · 로그에 넣지 않는다.
import { hasDatabase } from './db';

export const json = (status, body) => Response.json(body, { status, headers: { 'Cache-Control': 'no-store' } });

export async function readJson(request) {
  try {
    const body = await request.json();
    return body && typeof body === 'object' ? body : null;
  } catch {
    return null;
  }
}

/** DB 가 없으면 503, 처리 중 예외는 500 (오류 이름만 남긴다) */
export function api(handler) {
  return async (request, context) => {
    if (!hasDatabase()) return json(503, { error: 'not_configured' });
    try {
      return await handler(request, context);
    } catch (error) {
      console.error('demo-mall api error', request.method, new URL(request.url).pathname, error?.code ?? error?.name);
      return json(500, { error: 'server_error' });
    }
  };
}

export const str = (v, max) => (typeof v === 'string' && v.trim().length > 0 && v.length <= max ? v.trim() : null);
