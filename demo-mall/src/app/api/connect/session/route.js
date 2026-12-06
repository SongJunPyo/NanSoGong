// 연결 토큰 확인 (#465). /connect/session 화면(실행기가 연다)이 부른다.
import { verifyToken } from '@/lib/connectToken';
import { MALL_ID } from '@/mall/config';
import { config, json, readJson } from '../_http';

export const dynamic = 'force-dynamic';

export async function POST(request) {
  const { cfg, error } = config();
  if (error) return error;
  const body = await readJson(request);
  const claims = verifyToken(body?.token, cfg.signingKey, { typ: 'access', mall: MALL_ID, now: Date.now() });
  if (!claims) return json(401, { error: 'invalid_token' });
  return json(200, { loginId: claims.sub, returnUrl: claims.returnUrl ?? null });
}
