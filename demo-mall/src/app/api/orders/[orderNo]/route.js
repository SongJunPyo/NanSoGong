// 주문 하나 (#482). 결제 화면 · 주문 완료 화면이 부른다. 주문한 계정만.
// returnUrl: 결제 후 돌아갈 주소. 주문서 returnUrl + ?checkoutId= 가 연결 때 등록한 주소 아래일 때만 준다
import { MALL_ID } from '@/mall/config';
import { withCheckoutId } from '@/lib/checkoutRules';
import { safeReturnUrl } from '@/lib/returnUrl';
import { api, json } from '@/server/http';
import { getCheckout, getMember, getOrder } from '@/server/repo';
import { currentLoginId } from '@/server/session';

export const dynamic = 'force-dynamic';

export const GET = api(async (_request, { params }) => {
  const { orderNo } = await params;
  const loginId = await currentLoginId();
  if (!loginId) return json(401, { error: 'login_required' });
  const order = await getOrder(MALL_ID, orderNo);
  if (!order || order.memberId !== loginId) return json(404, { error: 'not_found' });
  const [checkout, member] = await Promise.all([getCheckout(MALL_ID, order.checkoutId), getMember(MALL_ID, loginId)]);
  const returnUrl = safeReturnUrl(withCheckoutId(checkout?.returnUrl, order.checkoutId), member.connectReturnUrl);
  return json(200, { order, memberName: member.name, returnUrl });
});
