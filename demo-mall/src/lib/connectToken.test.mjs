import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  allowedReturnUrl,
  connectConfig,
  issueAccessToken,
  issueCode,
  safeEqual,
  signToken,
  verifyToken,
} from './connectToken.js';

const RETURN = 'http://localhost:5173/';
const REDIRECT = 'http://localhost:5173/settings/integrations/malls/saebyeok/callback';

function access(now = 0) {
  return issueAccessToken({ loginId: 'cafe01', mall: 'saebyeok', returnUrl: RETURN, key: 'k', ttlHours: 168, now });
}

test('signs and verifies access token', () => {
  const { accessToken, expiresAt } = access();
  const claims = verifyToken(accessToken, 'k', { typ: 'access', mall: 'saebyeok', now: 1000 });
  assert.equal(claims.sub, 'cafe01');
  assert.equal(claims.returnUrl, RETURN);
  assert.equal(expiresAt, new Date(168 * 3600 * 1000).toISOString());
});

test('rejects tampered signature', () => {
  const { accessToken } = access();
  const last = accessToken.at(-1) === 'A' ? 'B' : 'A';
  assert.equal(verifyToken(accessToken.slice(0, -1) + last, 'k', { typ: 'access', mall: 'saebyeok', now: 0 }), null);
});

test('rejects tampered payload', () => {
  const { accessToken } = access();
  const [h, , s] = accessToken.split('.');
  const forged = Buffer.from(JSON.stringify({ typ: 'access', sub: 'other', mall: 'saebyeok', exp: 9e9 })).toString('base64url');
  assert.equal(verifyToken(`${h}.${forged}.${s}`, 'k', { typ: 'access', mall: 'saebyeok', now: 0 }), null);
});

test('rejects wrong key', () => {
  assert.equal(verifyToken(access().accessToken, 'other', { typ: 'access', mall: 'saebyeok', now: 0 }), null);
});

test('rejects expired token', () => {
  const after = 168 * 3600 * 1000 + 1000;
  assert.equal(verifyToken(access().accessToken, 'k', { typ: 'access', mall: 'saebyeok', now: after }), null);
});

test('rejects code used as access token', () => {
  const code = issueCode({ loginId: 'cafe01', mall: 'saebyeok', redirectUri: REDIRECT, returnUrl: RETURN, key: 'k', now: 0 });
  assert.equal(verifyToken(code, 'k', { typ: 'access', mall: 'saebyeok', now: 0 }), null);
  assert.equal(verifyToken(code, 'k', { typ: 'code', mall: 'saebyeok', now: 0 }).redirectUri, REDIRECT);
});

test('rejectsTokenForOtherMall', () => {
  assert.equal(verifyToken(access().accessToken, 'k', { typ: 'access', mall: 'hanbaguni', now: 0 }), null);
});

test('code expires after 5 minutes', () => {
  const code = issueCode({ loginId: 'cafe01', mall: 'saebyeok', redirectUri: REDIRECT, returnUrl: RETURN, key: 'k', now: 0 });
  assert.notEqual(verifyToken(code, 'k', { typ: 'code', mall: 'saebyeok', now: 299_000 }), null);
  assert.equal(verifyToken(code, 'k', { typ: 'code', mall: 'saebyeok', now: 301_000 }), null);
});

test('codes are unique', () => {
  const a = issueCode({ loginId: 'cafe01', mall: 'saebyeok', redirectUri: REDIRECT, returnUrl: RETURN, key: 'k', now: 0 });
  const b = issueCode({ loginId: 'cafe01', mall: 'saebyeok', redirectUri: REDIRECT, returnUrl: RETURN, key: 'k', now: 0 });
  assert.notEqual(a, b);
});

test('rejects malformed tokens', () => {
  for (const bad of [null, '', 'a.b', 'a.b.c.d', 'x.y.z']) {
    assert.equal(verifyToken(bad, 'k', { typ: 'access', mall: 'saebyeok', now: 0 }), null);
  }
  const noneAlg = signToken({ typ: 'access', sub: 'cafe01', mall: 'saebyeok', exp: 9e9 }, 'k').split('.');
  noneAlg[0] = Buffer.from(JSON.stringify({ alg: 'none', typ: 'JWT' })).toString('base64url');
  assert.equal(verifyToken(noneAlg.join('.'), 'k', { typ: 'access', mall: 'saebyeok', now: 0 }), null);
});

test('safeEqual', () => {
  assert.equal(safeEqual('a', 'a'), true);
  assert.equal(safeEqual('a', 'b'), false);
  assert.equal(safeEqual('a', 'ab'), false);
  assert.equal(safeEqual(undefined, 'a'), false);
});

test('connectConfig uses local defaults outside Vercel', () => {
  const cfg = connectConfig({});
  assert.equal(cfg.signingKey, 'local-connect-signing-key');
  assert.equal(cfg.clientSecret, 'local-mall-connect-secret');
  assert.deepEqual(cfg.redirectUris, [
    'http://localhost:5173/settings/integrations/malls/saebyeok/callback',
    'http://localhost:5173/settings/integrations/malls/hanbaguni/callback',
  ]);
  assert.equal(cfg.ttlHours, 168);
});

test('connectConfig uses local defaults only in development (any production server needs real values)', () => {
  assert.equal(connectConfig({ NODE_ENV: 'production' }), null);
  assert.equal(connectConfig({ NODE_ENV: 'production', CONNECT_SIGNING_KEY: 's', NANSOGONG_CLIENT_SECRET: 'c' }), null);
  assert.equal(connectConfig({ NODE_ENV: 'development' }).clientSecret, 'local-mall-connect-secret');
  assert.equal(connectConfig({ NODE_ENV: 'test' }).clientSecret, 'local-mall-connect-secret');
});

test('connectConfig on Vercel needs every value', () => {
  assert.equal(connectConfig({ VERCEL: '1' }), null);
  assert.equal(connectConfig({ VERCEL: '1', CONNECT_SIGNING_KEY: 's', NANSOGONG_CLIENT_SECRET: 'c' }), null);
  const cfg = connectConfig({
    VERCEL: '1',
    CONNECT_SIGNING_KEY: 's',
    NANSOGONG_CLIENT_SECRET: 'c',
    NANSOGONG_REDIRECT_URIS: ' https://a.example/cb , https://b.example/cb',
    CONNECT_TOKEN_TTL_HOURS: '24',
  });
  assert.deepEqual(cfg.redirectUris, ['https://a.example/cb', 'https://b.example/cb']);
  assert.equal(cfg.ttlHours, 24);
});

test('allowedReturnUrl', () => {
  assert.equal(allowedReturnUrl('http://localhost:5173/', [REDIRECT]), true);
  assert.equal(allowedReturnUrl('http://localhost:5174/', [REDIRECT]), false);
  assert.equal(allowedReturnUrl('http://evil.example/', ['https://evil.example/cb']), false);
  assert.equal(allowedReturnUrl('https://a.example/purchase', ['https://a.example/cb']), true);
  assert.equal(allowedReturnUrl('not a url', [REDIRECT]), false);
  assert.equal(allowedReturnUrl('javascript:alert(1)', [REDIRECT]), false);
});

test('allowedReturnUrl accepts http origin only when it is a registered redirect origin (dev server)', () => {
  assert.equal(allowedReturnUrl('http://10.0.0.5/', ['http://10.0.0.5/settings/integrations/malls/saebyeok/callback']), true);
  assert.equal(allowedReturnUrl('http://10.0.0.6/', ['http://10.0.0.5/settings/integrations/malls/saebyeok/callback']), false);
});
