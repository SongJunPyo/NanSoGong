// code → 연결 토큰 (#465). 난소공 서버(Spring)만 부른다. 비밀값(clientSecret)을 시간 일정 비교로 확인한다.
import { issueAccessToken, safeEqual, verifyToken } from '@/lib/connectToken';
import { MALL_ID } from '@/mall/config';
import { config, json, readJson } from '../_http';

export const dynamic = 'force-dynamic';

export async function POST(request) {
  const { cfg, error } = config();
  if (error) return error;
  const body = await readJson(request);
  if (!body || body.grantType !== 'authorization_code' || typeof body.code !== 'string'
      || typeof body.redirectUri !== 'string' || body.clientId !== 'nansogong') {
    return json(400, { error: 'invalid_request' });
  }
  if (!safeEqual(body.clientSecret, cfg.clientSecret)) return json(401, { error: 'invalid_client' });
  const now = Date.now();
  const code = verifyToken(body.code, cfg.signingKey, { typ: 'code', mall: MALL_ID, now });
  if (!code || code.redirectUri !== body.redirectUri) return json(400, { error: 'invalid_grant' });
  const { accessToken, expiresAt } = issueAccessToken({
    loginId: code.sub, mall: MALL_ID, returnUrl: code.returnUrl, key: cfg.signingKey, ttlHours: cfg.ttlHours, now,
  });
  return json(200, { accessToken, tokenType: 'Bearer', expiresAt, accountRef: code.sub });
}
