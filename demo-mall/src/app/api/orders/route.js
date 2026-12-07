// 주문 내역 (#482). 실행기 LIST_ORDERS 가 이 목록을 그린 화면(/mypage/order)을 읽는다
import { MALL_ID } from '@/mall/config';
import { api, json } from '@/server/http';
import { listOrders } from '@/server/repo';
import { currentLoginId } from '@/server/session';

export const dynamic = 'force-dynamic';

export const GET = api(async () => {
  const loginId = await currentLoginId();
  if (!loginId) return json(401, { error: 'login_required' });
  return json(200, { orders: await listOrders(MALL_ID, loginId) });
});
