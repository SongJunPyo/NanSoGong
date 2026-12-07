// "난소공과 연결하기" 서명 토큰 (#465). 서버(route handler)에서만 쓴다.
// 쇼핑몰에 아직 DB 가 없어서(#482) code · 연결 토큰을 저장하지 않고 HMAC-SHA256 서명(JWT HS256 모양)으로 확인한다.
//   code       : 허락 직후 발급, 5분. 난소공 서버가 /api/connect/token 에서 연결 토큰으로 바꾼다
//   access     : 연결 토큰, 기본 168시간. 실행기가 /connect/session 에서 로그인할 때 쓴다
// 한계: 저장소가 없어 code 를 5분 안에 다시 쓰는 것, 발급한 토큰을 취소하는 것은 막지 못한다 (README 지금 단계의 한계).

import { createHmac, randomBytes, timingSafeEqual } from 'node:crypto';

const HEADER = Buffer.from(JSON.stringify({ alg: 'HS256', typ: 'JWT' })).toString('base64url');
const CODE_TTL_MS = 5 * 60 * 1000;
const LOCAL_DEFAULTS = {
  signingKey: 'local-connect-signing-key',
  clientSecret: 'local-mall-connect-secret',
  redirectUris: [
    'http://localhost:5173/settings/integrations/malls/saebyeok/callback',
    'http://localhost:5173/settings/integrations/malls/hanbaguni/callback',
  ].join(','),
  ttlHours: '168',
};

const sign = (data, key) => createHmac('sha256', key).update(data).digest('base64url');

export function safeEqual(a, b) {
  if (typeof a !== 'string' || typeof b !== 'string') return false;
  const x = Buffer.from(a);
  const y = Buffer.from(b);
  return x.length === y.length && timingSafeEqual(x, y);
}

export function signToken(claims, key) {
  const body = `${HEADER}.${Buffer.from(JSON.stringify(claims)).toString('base64url')}`;
  return `${body}.${sign(body, key)}`;
}

export function verifyToken(token, key, { typ, mall, now }) {
  if (typeof token !== 'string') return null;
  const parts = token.split('.');
  if (parts.length !== 3 || parts[0] !== HEADER) return null;
  if (!safeEqual(parts[2], sign(`${parts[0]}.${parts[1]}`, key))) return null;
  let claims;
  try {
    claims = JSON.parse(Buffer.from(parts[1], 'base64url').toString('utf8'));
  } catch {
    return null;
  }
  if (!claims || claims.typ !== typ || claims.mall !== mall) return null;
  if (typeof claims.exp !== 'number' || claims.exp * 1000 <= now) return null;
  return claims;
}

export function issueCode({ loginId, mall, redirectUri, returnUrl, key, now }) {
  return signToken({
    typ: 'code',
    sub: loginId,
    mall,
    redirectUri,
    returnUrl,
    exp: Math.floor((now + CODE_TTL_MS) / 1000),
    jti: randomBytes(12).toString('base64url'),
  }, key);
}

export function issueAccessToken({ loginId, mall, returnUrl, key, ttlHours, now }) {
  const expMs = now + ttlHours * 3600 * 1000;
  const accessToken = signToken({
    typ: 'access',
    sub: loginId,
    mall,
    returnUrl,
    exp: Math.floor(expMs / 1000),
    jti: randomBytes(12).toString('base64url'),
  }, key);
  return { accessToken, expiresAt: new Date(expMs).toISOString() };
}

// 개발 서버(npm run dev)에서만 빠진 값에 로컬 기본값을 쓴다. 배포 · next start 처럼 production 으로 도는 곳은
// Vercel 이 아니어도 기본값을 쓰지 않는다 (공개 저장소의 기본 키로 운영되지 않게, #496 리뷰 4). 값이 없으면 null → API 는 503.
export function connectConfig(env = process.env) {
  const useDefaults = !env.VERCEL && env.NODE_ENV !== 'production';
  const pick = (name, fallback) => env[name] || (useDefaults ? fallback : null);
  const signingKey = pick('CONNECT_SIGNING_KEY', LOCAL_DEFAULTS.signingKey);
  const clientSecret = pick('NANSOGONG_CLIENT_SECRET', LOCAL_DEFAULTS.clientSecret);
  const redirectUris = pick('NANSOGONG_REDIRECT_URIS', LOCAL_DEFAULTS.redirectUris);
  if (!signingKey || !clientSecret || !redirectUris) return null;
  const ttlHours = Number(env.CONNECT_TOKEN_TTL_HOURS || LOCAL_DEFAULTS.ttlHours);
  return {
    signingKey,
    clientSecret,
    redirectUris: redirectUris.split(',').map((s) => s.trim()).filter(Boolean),
    ttlHours: Number.isFinite(ttlHours) && ttlHours > 0 ? ttlHours : 168,
  };
}

function parse(value) {
  try {
    return new URL(value);
  } catch {
    return null;
  }
}

const httpLike = (u) => u.protocol === 'https:' || u.protocol === 'http:';

// 결제 뒤 돌아갈 주소는 허용 콜백 주소(환경변수로 정한 목록)들과 출처가 같아야 한다.
// 목록에 있는 출처라면 http 도 받는다 (dev 서버 화면은 아직 http). javascript: 등 다른 scheme 은 막는다.
export function allowedReturnUrl(returnUrl, redirectUris) {
  const u = parse(returnUrl);
  if (!u || !httpLike(u) || u.username || u.password) return false;
  return redirectUris.some((r) => {
    const p = parse(r);
    return p && httpLike(p) && p.origin === u.origin;
  });
}
