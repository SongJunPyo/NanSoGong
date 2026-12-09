// 배송지 목록 바꾸기 (#482). 화면이 바꾼 뒤의 목록 전체를 보낸다
import { MALL_ID } from '@/mall/config';
import { api, json, readJson } from '@/server/http';
import { sanitizeAddresses } from '@/server/mall';
import { updateMember } from '@/server/repo';
import { currentLoginId } from '@/server/session';

export const dynamic = 'force-dynamic';

export const PUT = api(async (request) => {
  const loginId = await currentLoginId();
  if (!loginId) return json(401, { error: 'login_required' });
  const addresses = sanitizeAddresses((await readJson(request))?.addresses);
  if (!addresses) return json(400, { error: 'invalid_request' });
  const member = await updateMember(MALL_ID, loginId, { addresses });
  return json(200, { addresses: member.addresses });
});
