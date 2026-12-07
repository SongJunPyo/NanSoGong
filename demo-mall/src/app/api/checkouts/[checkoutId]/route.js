// 주문서 보기 (#482). 사장님 기기에서 링크로 연다. 로그인 안 했으면 401, 다른 계정 주문서면 403, 없으면 404
import { MALL_ID } from '@/mall/config';
import { viewError } from '@/lib/checkoutRules';
import { api, json } from '@/server/http';
import { getCheckout, getMember } from '@/server/repo';
import { currentLoginId } from '@/server/session';

export const dynamic = 'force-dynamic';

export const GET = api(async (_request, { params }) => {
  const { checkoutId } = await params;
  const loginId = await currentLoginId();
  if (!loginId) return json(401, { error: 'login_required' });
  const checkout = await getCheckout(MALL_ID, checkoutId);
  const denied = viewError(checkout, loginId);
  if (denied === 'NOT_FOUND') return json(404, { error: 'not_found' });
  if (denied) return json(403, { error: 'other_account' });
  const member = await getMember(MALL_ID, loginId);
  const { returnUrl, ...shown } = checkout;
  return json(200, {
    checkout: shown,
    member: { name: member.name, phone: member.phone, email: member.email },
    address: member.addresses.find((a) => a.id === checkout.addressId) ?? null,
    savedPayment: member.defaultPayment,
  });
});
