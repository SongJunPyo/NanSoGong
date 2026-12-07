// 계정 장바구니 조작 (#482, POST /external-cart/v2/add · change 흐름). 조작 하나씩 받는다 (lib/cart.js applyCartOp).
// 비로그인 장바구니는 화면 브라우저에 두고 로그인 때 합친다 (/api/session)
import { MALL_ID } from '@/mall/config';
import { api, json, readJson } from '@/server/http';
import { applyCart, cartOp } from '@/server/mall';
import { changeCart } from '@/server/repo';
import { currentLoginId } from '@/server/session';

export const dynamic = 'force-dynamic';

export const POST = api(async (request) => {
  const loginId = await currentLoginId();
  if (!loginId) return json(401, { error: 'login_required' });
  const op = cartOp(await readJson(request));
  if (!op) return json(400, { error: 'invalid_request' });
  const cart = await changeCart(MALL_ID, loginId, (current) => applyCart(current, op));
  return json(200, { cart });
});
