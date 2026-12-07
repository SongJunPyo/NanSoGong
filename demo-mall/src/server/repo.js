// 서버 전용: 회원 · 세션 · 주문서 · 주문 DB 작업 (#482).
// 상품 데이터(@/data/products)를 모르는 층이다. 줄 · 금액은 부르는 쪽(src/server/mall.js)이 만들어 넘긴다.
// node --test 로 DB 흐름 테스트(repo.test.mjs)를 돌리려고 상대 경로로만 가져온다.
//
// 바꾸는 작업은 모두 그 계정의 회원 행을 먼저 잠근다 (FOR UPDATE). 같은 계정의 작업은 한 줄로 서서,
// 같은 링크를 두 번 눌러도 주문 · 결제는 한 번만 일어난다.
import { createHash, randomBytes, randomInt } from 'node:crypto';
import { query, tx } from './db.js';
import { subtractLines } from '../lib/cart.js';
import { expireUnpaidCheckouts } from '../lib/checkout.js';
import { CHECKOUT_TTL_MS, cancelError, paymentError, placeOrderError } from '../lib/checkoutRules.js';

export const SESSION_TTL_MS = 30 * 24 * 60 * 60 * 1000;
const ID_CHARS = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';

export function randomId(prefix, len = 8) {
  let s = '';
  for (let i = 0; i < len; i += 1) s += ID_CHARS[randomInt(ID_CHARS.length)];
  return `${prefix}${s}`;
}

function newOrderNo(now = new Date()) {
  const p = (v) => String(v).padStart(2, '0');
  return `${String(now.getFullYear()).slice(2)}${p(now.getMonth() + 1)}${p(now.getDate())}${String(randomInt(1e7)).padStart(7, '0')}`;
}

export const hashToken = (token) => createHash('sha256').update(token).digest('hex');

const iso = (v) => (v ? new Date(v).toISOString() : null);

function toMember(r) {
  return r && {
    loginId: r.login_id,
    name: r.name,
    phone: r.phone,
    email: r.email,
    addresses: r.addresses,
    defaultPayment: r.default_payment,
    cart: r.cart,
    connectReturnUrl: r.connect_return_url,
  };
}

function toCheckout(r) {
  return r && {
    id: r.id,
    memberId: r.login_id,
    status: r.status,
    source: r.source,
    items: r.items,
    amounts: r.amounts,
    addressId: r.address_id,
    returnUrl: r.return_url,
    orderNo: r.order_no,
    createdAt: iso(r.created_at),
    expiresAt: iso(r.expires_at),
  };
}

function toOrder(r) {
  return r && {
    orderNo: r.order_no,
    checkoutId: r.checkout_id,
    memberId: r.login_id,
    items: r.items,
    amounts: r.amounts,
    paymentMethod: r.payment_method,
    address: r.address,
    orderStatus: r.order_status,
    paymentStatus: r.payment_status,
    orderedAt: iso(r.ordered_at),
    paidAt: iso(r.paid_at),
  };
}

async function lockMember(c, mall, loginId) {
  const { rows } = await c.query('SELECT * FROM mall_member WHERE mall = $1 AND login_id = $2 FOR UPDATE', [mall, loginId]);
  return rows[0] ? { row: rows[0], member: toMember(rows[0]) } : null;
}

// ── 회원 ──────────────────────────────────────────────

export async function getMemberRow(mall, loginId) {
  const { rows } = await query('SELECT * FROM mall_member WHERE mall = $1 AND login_id = $2', [mall, loginId]);
  return rows[0] ?? null;
}

export async function getMember(mall, loginId) {
  return toMember(await getMemberRow(mall, loginId));
}

/** 가입. 이미 있는 아이디면 false */
export async function createMember(mall, { loginId, passwordHash, name, phone, email, addresses = [], defaultPayment = null }) {
  const { rowCount } = await query(
    `INSERT INTO mall_member (mall, login_id, password_hash, name, phone, email, addresses, default_payment)
     VALUES ($1, $2, $3, $4, $5, $6, $7, $8) ON CONFLICT DO NOTHING`,
    [mall, loginId, passwordHash, name, phone, email, JSON.stringify(addresses), defaultPayment],
  );
  return rowCount === 1;
}

/** 회원의 배송지 · 기본 결제수단 · 장바구니 · 연결 주소 중 준 것만 바꾼다 */
export async function updateMember(mall, loginId, fields) {
  const cols = { addresses: 'addresses', defaultPayment: 'default_payment', cart: 'cart', connectReturnUrl: 'connect_return_url' };
  const sets = [];
  const values = [mall, loginId];
  Object.entries(cols).forEach(([key, col]) => {
    if (!(key in fields)) return;
    const v = fields[key];
    values.push(Array.isArray(v) ? JSON.stringify(v) : v);
    sets.push(`${col} = $${values.length}`);
  });
  if (sets.length === 0) return getMember(mall, loginId);
  const { rows } = await query(`UPDATE mall_member SET ${sets.join(', ')} WHERE mall = $1 AND login_id = $2 RETURNING *`, values);
  return toMember(rows[0]);
}

/** 장바구니를 회원 행을 잠근 채 바꾼다 (같은 계정의 동시 조작이 서로 덮지 않게). change(cart) → 새 장바구니 */
export async function changeCart(mall, loginId, change) {
  return tx(async (c) => {
    const locked = await lockMember(c, mall, loginId);
    if (!locked) return null;
    const cart = change(locked.member.cart);
    await c.query('UPDATE mall_member SET cart = $3 WHERE mall = $1 AND login_id = $2', [mall, loginId, JSON.stringify(cart)]);
    return cart;
  });
}

// ── 세션 ──────────────────────────────────────────────

/** 새 세션 토큰(쿠키에 넣을 원문)을 만든다 */
export async function createSession(mall, loginId, nowMs = Date.now()) {
  const token = randomBytes(32).toString('base64url');
  await query('INSERT INTO mall_session (token_hash, mall, login_id, expires_at) VALUES ($1, $2, $3, $4)', [
    hashToken(token), mall, loginId, new Date(nowMs + SESSION_TTL_MS),
  ]);
  return token;
}

/** 세션 토큰 → 로그인 아이디 (없거나 만료면 null) */
export async function sessionLoginId(mall, token) {
  if (!token) return null;
  const { rows } = await query('SELECT login_id FROM mall_session WHERE token_hash = $1 AND mall = $2 AND expires_at > now()', [hashToken(token), mall]);
  return rows[0]?.login_id ?? null;
}

export async function deleteSession(token) {
  if (token) await query('DELETE FROM mall_session WHERE token_hash = $1', [hashToken(token)]);
}

// ── 주문서 · 주문 ─────────────────────────────────────

/**
 * 주문서를 만든다. 같은 계정의 결제 안 된 이전 주문서는 만료시킨다 (lib/checkout.js 규칙, 계정당 결제할 수 있는 주문서 하나).
 * build(잠근 회원) 가 { source, items, amounts, addressId } 또는 { code, message } 를 돌려준다. code 면 아무것도 바꾸지 않고 그대로 돌려준다.
 * 돌아갈 주소는 회원이 연결 때 등록한 주소를 쓴다.
 */
export async function createCheckout(mall, loginId, build, nowMs = Date.now()) {
  return tx(async (c) => {
    const locked = await lockMember(c, mall, loginId);
    if (!locked) return null;
    // 잠근 회원(장바구니)으로 줄을 만든다. 잠그기 전에 읽으면 커밋 전인 담기가 빠질 수 있다
    const input = build(locked.member);
    if (input.code) return input;
    const { source, items, amounts, addressId } = input;
    const open = await c.query(
      `SELECT * FROM mall_checkout WHERE mall = $1 AND login_id = $2 AND status IN ('OPEN', 'PLACED')`, [mall, loginId]);
    const pending = await c.query(
      `SELECT * FROM mall_order WHERE mall = $1 AND login_id = $2 AND payment_status = 'PENDING'`, [mall, loginId]);
    const before = Object.fromEntries(open.rows.map((r) => [r.id, toCheckout(r)]));
    const orders = pending.rows.map(toOrder);
    const after = expireUnpaidCheckouts(before, orders, loginId);
    const expiredIds = Object.values(after.checkouts).filter((ck) => before[ck.id].status !== ck.status).map((ck) => ck.id);
    const canceledNos = after.orders.filter((o, i) => o.paymentStatus !== orders[i].paymentStatus).map((o) => o.orderNo);
    if (expiredIds.length) await c.query(`UPDATE mall_checkout SET status = 'EXPIRED' WHERE id = ANY($1)`, [expiredIds]);
    if (canceledNos.length) {
      await c.query(`UPDATE mall_order SET payment_status = 'CANCELED', order_status = 'CANCELED' WHERE order_no = ANY($1)`, [canceledNos]);
    }
    const id = randomId('CK');
    const { rows } = await c.query(
      `INSERT INTO mall_checkout (id, mall, login_id, status, source, items, amounts, address_id, return_url, created_at, expires_at)
       VALUES ($1, $2, $3, 'OPEN', $4, $5, $6, $7, $8, $9, $10) RETURNING *`,
      [id, mall, loginId, source, JSON.stringify(items), JSON.stringify(amounts), addressId, locked.member.connectReturnUrl,
        new Date(nowMs), new Date(nowMs + CHECKOUT_TTL_MS)],
    );
    return toCheckout(rows[0]);
  });
}

export async function getCheckout(mall, id) {
  const { rows } = await query('SELECT * FROM mall_checkout WHERE mall = $1 AND id = $2', [mall, id]);
  return toCheckout(rows[0]);
}

/** 주문서 → 주문(결제 대기). { ok, orderNo } 또는 { ok: false, code } */
export async function placeOrder(mall, loginId, checkoutId, paymentMethod, nowMs = Date.now()) {
  return tx(async (c) => {
    const locked = await lockMember(c, mall, loginId);
    if (!locked) return { ok: false, code: 'NOT_FOUND' };
    const { rows } = await c.query('SELECT * FROM mall_checkout WHERE mall = $1 AND id = $2', [mall, checkoutId]);
    const checkout = toCheckout(rows[0]);
    const denied = placeOrderError(checkout, loginId, nowMs);
    if (denied) return { ok: false, code: denied };
    const address = locked.member.addresses.find((a) => a.id === checkout.addressId) ?? null;
    const orderNo = newOrderNo(new Date(nowMs));
    await c.query(
      `INSERT INTO mall_order (order_no, mall, login_id, checkout_id, items, amounts, address, payment_method, order_status, payment_status, ordered_at)
       VALUES ($1, $2, $3, $4, $5, $6, $7, $8, 'ORDERED', 'PENDING', $9)`,
      [orderNo, mall, loginId, checkoutId, JSON.stringify(checkout.items), JSON.stringify(checkout.amounts),
        address && JSON.stringify(address), paymentMethod, new Date(nowMs)],
    );
    await c.query(`UPDATE mall_checkout SET status = 'PLACED', order_no = $2 WHERE id = $1`, [checkoutId, orderNo]);
    await c.query('UPDATE mall_member SET default_payment = $3 WHERE mall = $1 AND login_id = $2', [mall, loginId, paymentMethod]);
    return { ok: true, orderNo };
  });
}

async function lockedOrder(c, mall, orderNo) {
  const { rows } = await c.query('SELECT * FROM mall_order WHERE mall = $1 AND order_no = $2', [mall, orderNo]);
  const order = toOrder(rows[0]);
  if (!order) return { order: null, checkout: null };
  const ck = await c.query('SELECT * FROM mall_checkout WHERE id = $1', [order.checkoutId]);
  return { order, checkout: toCheckout(ck.rows[0]) };
}

/** 결제 승인. 장바구니에서 주문했으면 결제한 수량만큼 장바구니에서 뺀다 ([구매하기]는 장바구니를 건드리지 않는다) */
export async function completePayment(mall, loginId, orderNo, nowMs = Date.now()) {
  return tx(async (c) => {
    const locked = await lockMember(c, mall, loginId);
    if (!locked) return { ok: false, code: 'NOT_FOUND' };
    const { order, checkout } = await lockedOrder(c, mall, orderNo);
    const denied = paymentError(order, checkout, loginId, nowMs);
    if (denied) return { ok: false, code: denied };
    await c.query(`UPDATE mall_order SET payment_status = 'PAID', paid_at = $2 WHERE order_no = $1`, [orderNo, new Date(nowMs)]);
    if (checkout.source !== 'DIRECT') {
      const cart = subtractLines(locked.member.cart, order.items);
      await c.query('UPDATE mall_member SET cart = $3 WHERE mall = $1 AND login_id = $2', [mall, loginId, JSON.stringify(cart)]);
    }
    return { ok: true };
  });
}

/** 결제 취소 → 주문서를 다시 결제 전(OPEN)으로 */
export async function cancelPayment(mall, loginId, orderNo) {
  return tx(async (c) => {
    const locked = await lockMember(c, mall, loginId);
    if (!locked) return { ok: false, code: 'NOT_FOUND' };
    const { order, checkout } = await lockedOrder(c, mall, orderNo);
    const denied = cancelError(order, loginId);
    if (denied) return { ok: false, code: denied };
    await c.query(`UPDATE mall_order SET payment_status = 'CANCELED', order_status = 'CANCELED' WHERE order_no = $1`, [orderNo]);
    if (checkout?.status === 'PLACED' && checkout.orderNo === orderNo) {
      await c.query(`UPDATE mall_checkout SET status = 'OPEN', order_no = NULL WHERE id = $1`, [checkout.id]);
    }
    return { ok: true, checkoutId: order.checkoutId };
  });
}

export async function getOrder(mall, orderNo) {
  const { rows } = await query('SELECT * FROM mall_order WHERE mall = $1 AND order_no = $2', [mall, orderNo]);
  return toOrder(rows[0]);
}

/** 최근 주문부터 */
export async function listOrders(mall, loginId) {
  const { rows } = await query('SELECT * FROM mall_order WHERE mall = $1 AND login_id = $2 ORDER BY ordered_at DESC, order_no DESC LIMIT 100', [mall, loginId]);
  return rows.map(toOrder);
}
