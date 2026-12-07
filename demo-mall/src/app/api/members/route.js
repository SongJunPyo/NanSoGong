// 회원가입 (#482). 가입하면 바로 로그인한다. 비밀번호는 해시로만 저장한다
import { MALL_ID } from '@/mall/config';
import { api, json, readJson, str } from '@/server/http';
import { meView, mergeGuestCart } from '@/server/mall';
import { hashPassword } from '@/server/password';
import { createMember, getMember, updateMember } from '@/server/repo';
import { startSession } from '@/server/session';

export const dynamic = 'force-dynamic';

export const POST = api(async (request) => {
  const body = await readJson(request);
  const form = {
    loginId: str(body?.loginId, 50),
    password: typeof body?.password === 'string' && body.password.length >= 4 && body.password.length <= 100 ? body.password : null,
    name: str(body?.name, 100),
    phone: str(body?.phone, 30),
    email: str(body?.email, 200),
  };
  if (Object.values(form).some((v) => !v)) return json(400, { error: 'invalid_request', message: '입력한 값을 다시 확인해주세요.' });
  const created = await createMember(MALL_ID, { ...form, passwordHash: hashPassword(form.password) });
  if (!created) return json(409, { error: 'duplicate', message: '이미 사용 중인 아이디예요. 다른 아이디를 입력해 주세요.' });
  await startSession(request, form.loginId);
  const guest = Array.isArray(body?.guestCart) ? body.guestCart : [];
  const member = guest.length
    ? await updateMember(MALL_ID, form.loginId, { cart: mergeGuestCart([], guest) })
    : await getMember(MALL_ID, form.loginId);
  return json(200, meView(member));
});
