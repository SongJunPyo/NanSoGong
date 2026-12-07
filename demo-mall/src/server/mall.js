// 서버 전용: 화면 요청 값 확인 · 주문서 줄 만들기 (#482). 상품 데이터(코드)를 아는 층이다. DB 작업은 repo.js.
// 화면이 보낸 장바구니 · 배송지는 그대로 믿지 않고 모양 · 수량을 다시 확인한다.
import { DEFAULT_MAX_EA, getDeal, getSeller } from '@/data/products';
import { applyCartOp, mergeLines, isValidQuantity } from '@/lib/cart';
import { calcAmounts, cartLines } from '@/lib/lines';
import { expectedDeliveryDate } from '@/lib/facts';
import { PAYMENT_METHODS } from '@/lib/payment';
import { randomId } from './repo';

const MAX_CART_LINES = 100;
const MAX_ADDRESSES = 20;
const ADDRESS_FIELDS = ['label', 'receiverName', 'receiverPhone', 'address1', 'address2', 'pickupPlace', 'entrance'];

export const maxOf = (dealNo) => getDeal(dealNo)?.product.maxEa ?? DEFAULT_MAX_EA;
export const isPaymentCode = (code) => PAYMENT_METHODS.some((m) => m.code === code);

/** 화면에 주는 로그인 상태 (/api/me). 비밀번호 해시 · 연결 주소는 주지 않는다 */
export function meView(member) {
  if (!member) return { session: null };
  return {
    session: member.loginId,
    member: { loginId: member.loginId, name: member.name, phone: member.phone, email: member.email },
    addresses: member.addresses,
    payment: member.defaultPayment,
    cart: member.cart,
  };
}

/** 장바구니 줄 확인: 있는 상품 · 1 이상 최대 수량 이하 정수만, 같은 상품은 합친다 */
export function sanitizeCart(items) {
  if (!Array.isArray(items)) return null;
  const valid = items
    .slice(0, MAX_CART_LINES)
    .filter((it) => it && typeof it.dealNo === 'string' && getDeal(it.dealNo) && isValidQuantity(it.quantity, maxOf(it.dealNo)))
    .map((it) => ({ dealNo: it.dealNo, quantity: it.quantity, selected: it.selected !== false }));
  return mergeLines([], valid, maxOf);
}

/** 화면이 보낸 장바구니 조작 확인 (lib/cart.js applyCartOp 모양). 틀리면 null */
export function cartOp(body) {
  const dealOk = (no) => typeof no === 'string' && Boolean(getDeal(no));
  const listOk = (nos) => Array.isArray(nos) && nos.length <= MAX_CART_LINES && nos.every((no) => typeof no === 'string');
  switch (body?.type) {
    case 'add':
    case 'quantity':
      return dealOk(body.dealNo) && isValidQuantity(body.quantity, maxOf(body.dealNo))
        ? { type: body.type, dealNo: body.dealNo, quantity: body.quantity } : null;
    case 'select':
      return listOk(body.dealNos) && typeof body.selected === 'boolean' ? { type: 'select', dealNos: body.dealNos, selected: body.selected } : null;
    case 'remove':
      return listOk(body.dealNos) ? { type: 'remove', dealNos: body.dealNos } : null;
    default:
      return null;
  }
}

/** 장바구니에 조작 하나를 적용하고 다시 확인한다 */
export function applyCart(cart, op) {
  return sanitizeCart(applyCartOp(cart, op, maxOf)) ?? cart;
}

/** 비로그인 장바구니를 계정 장바구니에 합친다 */
export function mergeGuestCart(cart, guest) {
  return mergeLines(cart, sanitizeCart(guest) ?? [], maxOf);
}

/** 배송지 목록 확인: 글자 칸만 받고, 기본 배송지는 하나(있으면 첫 번째로) */
export function sanitizeAddresses(list) {
  if (!Array.isArray(list) || list.length > MAX_ADDRESSES) return null;
  const out = [];
  for (const a of list) {
    if (!a || typeof a !== 'object') return null;
    const clean = { id: typeof a.id === 'string' && /^AD[A-Z0-9]{1,8}$/.test(a.id) ? a.id : randomId('AD', 4), isDefault: a.isDefault === true };
    for (const f of ADDRESS_FIELDS) {
      const v = a[f] ?? '';
      if (typeof v !== 'string' || v.length > 200) return null;
      clean[f] = v;
    }
    out.push(clean);
  }
  const def = out.findIndex((a) => a.isDefault);
  return out.map((a, i) => ({ ...a, isDefault: i === (def < 0 ? 0 : def) }));
}

/**
 * 주문서 입력 만들기. direct = [{ dealNo, quantity }] 면 그 상품만(상품 상세 [구매하기]), 없으면 장바구니에서 고른 상품.
 * 줄마다 판매자 이름 · 도착 예정일을 만든 시각으로 고정한다 (실행기가 승인 범위와 대조한다).
 * 결과: { source, items, amounts, addressId } 또는 { code, message }
 */
export function checkoutInput(member, direct, nowMs = Date.now()) {
  const address = member.addresses.find((a) => a.isDefault);
  if (!address) return { code: 'ADDRESS_REQUIRED', message: '배송지를 입력해주세요' };
  let lines;
  if (direct) {
    if (!Array.isArray(direct) || direct.some((d) => !d || !getDeal(d.dealNo) || !isValidQuantity(d.quantity, maxOf(d.dealNo)))) {
      return { code: 'INVALID_QUANTITY', message: '수량을 다시 확인해주세요' };
    }
    lines = cartLines(direct.map((d) => ({ dealNo: d.dealNo, quantity: d.quantity, selected: true })));
    if (lines.some((l) => l.unavailable)) return { code: 'SOLD_OUT', message: '품절된 상품이 있어요' };
  } else {
    lines = cartLines(member.cart).filter((l) => l.selected && !l.unavailable);
  }
  if (lines.length === 0) return { code: 'EMPTY', message: '상품을 선택해주세요' };
  const items = lines.map((l) => ({
    dealNo: l.dealNo,
    productNo: l.product.no,
    sellerId: l.sellerId,
    sellerName: getSeller(l.sellerId).name,
    name: l.product.name,
    optionName: l.deal.optionName,
    quantity: l.quantity,
    basePrice: l.basePrice,
    salesPrice: l.salesPrice,
    expectedDeliveryDate: expectedDeliveryDate(l.product, nowMs),
  }));
  return { source: direct ? 'DIRECT' : 'CART', items, amounts: calcAmounts(items), addressId: address.id };
}
