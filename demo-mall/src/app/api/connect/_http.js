// /api/connect/* 공통: JSON 읽기 · 응답. 토큰 · code · 비밀값은 응답 오류 · 로그에 넣지 않는다.
import { connectConfig } from '@/lib/connectToken';

export const json = (status, body) => Response.json(body, { status, headers: { 'Cache-Control': 'no-store' } });

export async function readJson(request) {
  try {
    const body = await request.json();
    return body && typeof body === 'object' ? body : null;
  } catch {
    return null;
  }
}

// 설정이 없으면(Vercel 에 비밀값 없음) null 과 503 응답을 함께 준다
export function config() {
  const cfg = connectConfig();
  return cfg ? { cfg } : { error: json(503, { error: 'not_configured' }) };
}
