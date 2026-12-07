// 로그인 · 로그아웃 (#482). 로그인하면 비로그인 장바구니(guestCart)를 계정 장바구니에 합친다
import { MALL_ID } from '@/mall/config';
import { api, json, readJson, str } from '@/server/http';
import { meView, mergeGuestCart } from '@/server/mall';
import { verifyPassword } from '@/server/password';
import { getMemberRow, getMember, updateMember } from '@/server/repo';
import { endSession, startSession } from '@/server/session';

export const dynamic = 'force-dynamic';

export const POST = api(async (request) => {
  const body = await readJson(request);
  const loginId = str(body?.loginId, 50);
  const password = typeof body?.password === 'string' ? body.password : '';
  const row = loginId ? await getMemberRow(MALL_ID, loginId) : null;
  if (!row || !verifyPassword(password, row.password_hash)) {
    return json(401, { error: 'invalid_login', message: '아이디 또는 비밀번호를 확인해주세요.' });
  }
  await startSession(request, loginId);
  const member = await getMember(MALL_ID, loginId);
  const guest = Array.isArray(body?.guestCart) ? body.guestCart : [];
  const merged = guest.length ? await updateMember(MALL_ID, loginId, { cart: mergeGuestCart(member.cart, guest) }) : member;
  return json(200, meView(merged));
});

export const DELETE = api(async () => {
  await endSession();
  return json(200, { session: null });
});
