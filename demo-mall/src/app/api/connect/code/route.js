// "난소공과 연결하기" 허락 → code 발급 (#465). 허락 화면이 부른다.
// dryRun: true 면 clientId · redirectUri · returnUrl 만 확인하고 code 는 주지 않는다 (화면이 버튼을 보이기 전 확인).
// 계정은 서버 로그인 세션으로 정한다 (#482. 화면이 보낸 loginId 는 쓰지 않는다). code 를 주면 결제 후 돌아갈 주소를 계정에 등록한다.
import { allowedReturnUrl, issueCode } from '@/lib/connectToken';
import { MALL_ID } from '@/mall/config';
import { hasDatabase } from '@/server/db';
import { updateMember } from '@/server/repo';
import { currentLoginId } from '@/server/session';
import { config, json, readJson } from '../_http';

export const dynamic = 'force-dynamic';

export async function POST(request) {
  const { cfg, error } = config();
  if (error) return error;
  if (!hasDatabase()) return json(503, { error: 'not_configured' });
  const body = await readJson(request);
  const { clientId, redirectUri, returnUrl, dryRun } = body ?? {};
  const valid = clientId === 'nansogong'
    && typeof redirectUri === 'string' && cfg.redirectUris.includes(redirectUri)
    && typeof returnUrl === 'string' && allowedReturnUrl(returnUrl, cfg.redirectUris);
  if (!valid) return json(400, { error: 'invalid_request' });
  if (dryRun === true) return json(200, { ok: true });
  const loginId = await currentLoginId();
  if (!loginId) return json(401, { error: 'login_required' });
  await updateMember(MALL_ID, loginId, { connectReturnUrl: returnUrl });
  const code = issueCode({ loginId, mall: MALL_ID, redirectUri, returnUrl, key: cfg.signingKey, now: Date.now() });
  return json(200, { code });
}
