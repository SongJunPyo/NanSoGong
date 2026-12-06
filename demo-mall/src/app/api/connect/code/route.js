// "난소공과 연결하기" 허락 → code 발급 (#465). 허락 화면이 부른다.
// dryRun: true 면 clientId · redirectUri · returnUrl 만 확인하고 code 는 주지 않는다 (화면이 버튼을 보이기 전 확인).
// 한계: 쇼핑몰 로그인이 아직 브라우저 저장소라 loginId 를 그대로 믿는다 (#482 에서 서버 세션으로 바꾼다).
import { allowedReturnUrl, issueCode } from '@/lib/connectToken';
import { MALL_ID } from '@/mall/config';
import { config, json, readJson } from '../_http';

export const dynamic = 'force-dynamic';

export async function POST(request) {
  const { cfg, error } = config();
  if (error) return error;
  const body = await readJson(request);
  const { clientId, redirectUri, returnUrl, loginId, dryRun } = body ?? {};
  const valid = clientId === 'nansogong'
    && typeof redirectUri === 'string' && cfg.redirectUris.includes(redirectUri)
    && typeof returnUrl === 'string' && allowedReturnUrl(returnUrl, cfg.redirectUris);
  if (!valid) return json(400, { error: 'invalid_request' });
  if (dryRun === true) return json(200, { ok: true });
  if (typeof loginId !== 'string' || loginId.length < 1 || loginId.length > 50) {
    return json(400, { error: 'invalid_request' });
  }
  const code = issueCode({ loginId, mall: MALL_ID, redirectUri, returnUrl, key: cfg.signingKey, now: Date.now() });
  return json(200, { code });
}
