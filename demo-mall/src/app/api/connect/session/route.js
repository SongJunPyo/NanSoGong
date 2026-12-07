// 연결 토큰으로 로그인 (#465). /connect/session 화면(실행기가 연다)이 부른다.
// 토큰이 맞고 그 계정이 이 쇼핑몰 DB 에 있으면 로그인 세션 쿠키를 만들고, 결제 후 돌아갈 주소를 계정에 등록한다 (#482)
import { verifyToken } from '@/lib/connectToken';
import { MALL_ID } from '@/mall/config';
import { hasDatabase } from '@/server/db';
import { getMember, updateMember } from '@/server/repo';
import { startSession } from '@/server/session';
import { config, json, readJson } from '../_http';

export const dynamic = 'force-dynamic';

export async function POST(request) {
  const { cfg, error } = config();
  if (error) return error;
  if (!hasDatabase()) return json(503, { error: 'not_configured' });
  const body = await readJson(request);
  const claims = verifyToken(body?.token, cfg.signingKey, { typ: 'access', mall: MALL_ID, now: Date.now() });
  if (!claims || !(await getMember(MALL_ID, claims.sub))) return json(401, { error: 'invalid_token' });
  await startSession(request, claims.sub);
  if (claims.returnUrl) await updateMember(MALL_ID, claims.sub, { connectReturnUrl: claims.returnUrl });
  return json(200, { loginId: claims.sub, returnUrl: claims.returnUrl ?? null });
}
