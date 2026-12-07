// 결제 승인 · 취소 (#482, POST /order/v1/payment-complete · payment-cancel 흐름). body.action = 'complete' | 'cancel'
// 승인은 결제 대기 · 주문서 30분 안에서 한 번만 된다. 취소하면 주문서가 다시 결제 전으로 돌아간다
import { MALL_ID } from '@/mall/config';
import { api, json, readJson } from '@/server/http';
import { cancelPayment, completePayment } from '@/server/repo';
import { currentLoginId } from '@/server/session';

export const dynamic = 'force-dynamic';

const STATUS = { NOT_FOUND: 404, OTHER_ACCOUNT: 403, NOT_PENDING: 409, EXPIRED: 409 };

export const POST = api(async (request, { params }) => {
  const { orderNo } = await params;
  const loginId = await currentLoginId();
  if (!loginId) return json(401, { error: 'login_required' });
  const action = (await readJson(request))?.action;
  if (action !== 'complete' && action !== 'cancel') return json(400, { error: 'invalid_request' });
  const res = action === 'complete' ? await completePayment(MALL_ID, loginId, orderNo) : await cancelPayment(MALL_ID, loginId, orderNo);
  if (!res.ok) return json(STATUS[res.code] ?? 409, { error: 'rejected', code: res.code });
  return json(200, res);
});
