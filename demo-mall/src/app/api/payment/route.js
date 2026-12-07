// 기본 결제수단 바꾸기 (#482)
import { MALL_ID } from '@/mall/config';
import { api, json, readJson } from '@/server/http';
import { isPaymentCode } from '@/server/mall';
import { updateMember } from '@/server/repo';
import { currentLoginId } from '@/server/session';

export const dynamic = 'force-dynamic';

export const PUT = api(async (request) => {
  const loginId = await currentLoginId();
  if (!loginId) return json(401, { error: 'login_required' });
  const code = (await readJson(request))?.code;
  if (!isPaymentCode(code)) return json(400, { error: 'invalid_request' });
  const member = await updateMember(MALL_ID, loginId, { defaultPayment: code });
  return json(200, { payment: member.defaultPayment });
});
