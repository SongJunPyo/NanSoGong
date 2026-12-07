// 서버 전용: 로그인 세션 쿠키 (#482). httpOnly 라 화면 스크립트는 읽지 못한다.
// 쇼핑몰마다 도메인이 달라 쿠키 이름은 하나로 둔다. https 로 온 요청이면 Secure 를 붙인다 (로컬 http 개발 서버는 빼고).
import { cookies } from 'next/headers';
import { MALL_ID } from '@/mall/config';
import { SESSION_TTL_MS, createSession, deleteSession, sessionLoginId } from './repo';

const COOKIE = 'mall_session';

function isHttps(request) {
  const forwarded = request.headers.get('x-forwarded-proto');
  return (forwarded ? forwarded.split(',')[0].trim() : new URL(request.url).protocol.replace(':', '')) === 'https';
}

/** 지금 요청의 로그인 아이디 (없으면 null) */
export async function currentLoginId() {
  return sessionLoginId(MALL_ID, (await cookies()).get(COOKIE)?.value);
}

export async function startSession(request, loginId) {
  const store = await cookies();
  await deleteSession(store.get(COOKIE)?.value);
  const token = await createSession(MALL_ID, loginId);
  store.set(COOKIE, token, {
    httpOnly: true,
    sameSite: 'lax',
    secure: isHttps(request),
    path: '/',
    maxAge: Math.floor(SESSION_TTL_MS / 1000),
  });
}

export async function endSession() {
  const store = await cookies();
  await deleteSession(store.get(COOKIE)?.value);
  store.delete(COOKIE);
}
