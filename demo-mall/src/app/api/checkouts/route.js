// 주문서 만들기 (#482, POST /order/v2/proceed-to-checkout 흐름).
// body.items = [{ dealNo, quantity }] 면 그 상품만(상품 상세 [구매하기], 장바구니는 그대로), 없으면 장바구니에서 고른 상품.
// 같은 계정의 결제 안 된 이전 주문서는 만료된다 (repo.createCheckout)
import { MALL_ID } from '@/mall/config';
import { api, json, readJson } from '@/server/http';
import { checkoutInput } from '@/server/mall';
import { createCheckout } from '@/server/repo';
import { currentLoginId } from '@/server/session';

export const dynamic = 'force-dynamic';

export const POST = api(async (request) => {
  const loginId = await currentLoginId();
  if (!loginId) return json(401, { error: 'login_required', code: 'LOGIN_REQUIRED' });
  const body = await readJson(request);
  const res = await createCheckout(MALL_ID, loginId, (member) => checkoutInput(member, body?.items ?? null));
  if (!res) return json(401, { error: 'login_required', code: 'LOGIN_REQUIRED' });
  if (res.code) return json(400, { error: 'invalid_request', code: res.code, message: res.message });
  return json(200, { checkoutId: res.id });
});
