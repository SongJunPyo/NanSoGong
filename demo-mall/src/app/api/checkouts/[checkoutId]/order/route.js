// 주문서 → 주문(결제 대기) (#482, POST /order/v2/place-order 흐름). 결제할 수 있는 주문서는 결제 전 · 30분 안 · 만든 계정만
import { MALL_ID } from '@/mall/config';
import { api, json, readJson } from '@/server/http';
import { isPaymentCode } from '@/server/mall';
import { placeOrder } from '@/server/repo';
import { currentLoginId } from '@/server/session';

export const dynamic = 'force-dynamic';

const STATUS = { NOT_FOUND: 404, OTHER_ACCOUNT: 403, NOT_OPEN: 409, EXPIRED: 409 };

export const POST = api(async (request, { params }) => {
  const { checkoutId } = await params;
  const loginId = await currentLoginId();
  if (!loginId) return json(401, { error: 'login_required' });
  const paymentMethod = (await readJson(request))?.paymentMethod;
  if (!isPaymentCode(paymentMethod)) return json(400, { error: 'invalid_request' });
  const res = await placeOrder(MALL_ID, loginId, checkoutId, paymentMethod);
  if (!res.ok) return json(STATUS[res.code] ?? 409, { error: 'rejected', code: res.code });
  return json(200, { orderNo: res.orderNo });
});
