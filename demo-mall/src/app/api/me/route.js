// 지금 로그인 상태 · 회원 정보 · 배송지 · 기본 결제수단 · 장바구니 (#482). 화면이 처음 열릴 때 부른다
import { MALL_ID } from '@/mall/config';
import { api, json } from '@/server/http';
import { meView } from '@/server/mall';
import { getMember } from '@/server/repo';
import { currentLoginId } from '@/server/session';

export const dynamic = 'force-dynamic';

export const GET = api(async () => {
  const loginId = await currentLoginId();
  return json(200, meView(loginId ? await getMember(MALL_ID, loginId) : null));
});
