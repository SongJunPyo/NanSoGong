'use client';

// 가짜 백엔드: 화면 설계 단계라서 브라우저 저장소(localStorage)에 둔다.
// 함수 이름은 컬리 API 흐름(add → proceed-to-checkout → place-order → payment-complete)에 맞췄다.
// 다음 단계에서 같은 이름의 /api 호출로 바꾼다. 그 전까지는 같은 브라우저 안에서만 이어진다.

import { create } from 'zustand';
import { persist, createJSONStorage } from 'zustand/middleware';
import { DEFAULT_MAX_EA, getDeal, getSeller, shippingFee } from '@/data/products';
import { MALL } from '@/mall/config';
import { isValidQuantity, mergeLines, subtractLines } from '@/lib/cart';
import { expireUnpaidCheckouts } from '@/lib/checkout';
import { expectedDeliveryDate } from '@/lib/facts';

const GUEST = '__guest';
const maxOf = (dealNo) => getDeal(dealNo)?.product.maxEa ?? DEFAULT_MAX_EA;
const SERVER_STORAGE = { getItem: () => null, setItem: () => {}, removeItem: () => {} };
const CHECKOUT_TTL_MS = 30 * 60 * 1000;

const SEED_MEMBER = {
  loginId: 'cafe01',
  password: 'demo1234',
  name: '한빛카페',
  phone: '010-0000-1234',
  email: 'cafe01@example.com',
};

const SEED_ADDRESS = {
  id: 'AD1',
  label: '매장',
  receiverName: '한빛카페',
  receiverPhone: '010-0000-1234',
  address1: '서울특별시 성동구 가상로 12',
  address2: '1층 한빛카페',
  isDefault: true,
  pickupPlace: '문 앞',
  entrance: '공동현관 없음',
};

// 다른 탭이 저장소에 쓴 상태를 다시 읽는다 (zustand persist 는 다른 탭의 변경을 스스로 읽지 않는다).
// 저장소가 localStorage 라 동기로 끝난다. 주문서 · 결제를 바꾸기 전에 불러, 만료된 주문서를 결제하거나
// 이 탭의 옛 상태를 저장해 다른 탭이 만든 주문서를 지우지 않게 한다 (#516 리뷰)
function syncFromOtherTabs() {
  if (typeof window !== 'undefined') useMall.persist.rehydrate();
}

function randomId(prefix, len = 8) {
  const chars = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
  let s = '';
  for (let i = 0; i < len; i += 1) s += chars[Math.floor(Math.random() * chars.length)];
  return `${prefix}${s}`;
}

function orderNo() {
  const d = new Date();
  const p = (v) => String(v).padStart(2, '0');
  const tail = String(Math.floor(Math.random() * 1e7)).padStart(7, '0');
  return `${String(d.getFullYear()).slice(2)}${p(d.getMonth() + 1)}${p(d.getDate())}${tail}`;
}

// 배송비는 판매자별로 계산해서 더한다 (새벽곳간은 판매자가 하나뿐이라 기존 규칙과 같다)
export function sellerSubtotals(lines) {
  const by = {};
  lines.forEach((l) => {
    by[l.sellerId] = (by[l.sellerId] ?? 0) + l.salesPrice * l.quantity;
  });
  return by;
}

export function calcAmounts(lines) {
  const productTotal = lines.reduce((s, l) => s + l.basePrice * l.quantity, 0);
  const salesTotal = lines.reduce((s, l) => s + l.salesPrice * l.quantity, 0);
  const discount = productTotal - salesTotal;
  const subs = sellerSubtotals(lines);
  const deliveryFee = Object.entries(subs).reduce((s, [id, sub]) => s + shippingFee(getSeller(id), sub), 0);
  return { productTotal, discount, deliveryFee, total: salesTotal + deliveryFee, salesTotal, sellerCount: Object.keys(subs).length };
}

export function cartLines(items) {
  return items
    .map((it) => {
      const found = getDeal(it.dealNo);
      if (!found) return null;
      const { product, deal } = found;
      return {
        ...it,
        product,
        deal,
        sellerId: product.seller.id,
        basePrice: deal.basePrice,
        salesPrice: deal.salesPrice,
        unavailable: deal.isSoldOut,
      };
    })
    .filter(Boolean);
}

export const useMall = create(
  persist(
    (set, get) => ({
      members: { [SEED_MEMBER.loginId]: SEED_MEMBER },
      addresses: { [SEED_MEMBER.loginId]: [SEED_ADDRESS] },
      payments: { [SEED_MEMBER.loginId]: MALL.defaultPayment },
      session: null,
      carts: {},
      checkouts: {},
      orders: [],
      // 계정별 "난소공과 연결하기" 정보 { [loginId]: { returnUrl } }. 연결 기능에서 채운다 (#457 결정 11)
      connections: {},

      // 로그인 · 회원
      login(loginId, password) {
        const m = get().members[loginId];
        if (!m || m.password !== password) return { ok: false, message: '아이디 또는 비밀번호를 확인해주세요.' };
        get().startSession(loginId);
        return { ok: true };
      },
      // 난소공 연결 토큰으로 로그인 (#465, /connect/session). 토큰은 서버가 확인했다. 이 브라우저에 없는 회원이면 실패
      loginAs(loginId) {
        if (!get().members[loginId]) return { ok: false };
        get().startSession(loginId);
        return { ok: true };
      },
      // 비로그인 장바구니를 계정 장바구니에 합친다 (최대 수량에서 자르고, 기존 줄은 새 객체로)
      startSession(loginId) {
        const carts = { ...get().carts };
        carts[loginId] = mergeLines(carts[loginId] ?? [], carts[GUEST] ?? [], maxOf);
        delete carts[GUEST];
        set({ session: loginId, carts });
      },
      // 연결 때 등록한 결제 후 돌아갈 주소 (#457 결정 11). 결제 완료 화면이 이 주소와 맞을 때만 돌려보낸다
      rememberConnection(loginId, returnUrl) {
        set((s) => ({ connections: { ...s.connections, [loginId]: { returnUrl } } }));
      },
      logout() {
        set({ session: null });
      },
      signup(form) {
        if (get().members[form.loginId]) return { ok: false, message: '이미 사용 중인 아이디예요. 다른 아이디를 입력해 주세요.' };
        set((s) => ({
          members: { ...s.members, [form.loginId]: form },
          addresses: { ...s.addresses, [form.loginId]: [] },
          payments: { ...s.payments, [form.loginId]: null },
        }));
        return { ok: true };
      },

      // 장바구니 (POST /external-cart/v2/add · change)
      addToCart(dealNo, quantity) {
        const key = get().session ?? GUEST;
        const current = get().carts[key] ?? [];
        const merged = current.some((x) => x.dealNo === dealNo);
        const items = mergeLines(current, [{ dealNo, quantity, selected: true }], maxOf);
        set((s) => ({ carts: { ...s.carts, [key]: items }, lastAdded: { dealNo, at: Date.now(), merged } }));
      },
      changeQuantity(dealNo, quantity) {
        const key = get().session ?? GUEST;
        set((s) => ({
          carts: {
            ...s.carts,
            [key]: (s.carts[key] ?? []).map((x) => (x.dealNo === dealNo ? { ...x, quantity } : x)),
          },
        }));
      },
      toggleSelect(dealNos, selected) {
        const key = get().session ?? GUEST;
        set((s) => ({
          carts: {
            ...s.carts,
            [key]: (s.carts[key] ?? []).map((x) => (dealNos.includes(x.dealNo) ? { ...x, selected } : x)),
          },
        }));
      },
      removeFromCart(dealNos) {
        const key = get().session ?? GUEST;
        set((s) => ({ carts: { ...s.carts, [key]: (s.carts[key] ?? []).filter((x) => !dealNos.includes(x.dealNo)) } }));
      },

      // 배송지 · 결제수단 (계정에 저장된 값)
      saveAddress(address) {
        const me = get().session;
        const list = [...(get().addresses[me] ?? [])];
        const next = address.id ? address : { ...address, id: randomId('AD', 4) };
        const isFirst = list.length === 0;
        let updated = list.some((a) => a.id === next.id) ? list.map((a) => (a.id === next.id ? next : a)) : [...list, next];
        if (next.isDefault || isFirst) updated = updated.map((a) => ({ ...a, isDefault: a.id === next.id }));
        set((s) => ({ addresses: { ...s.addresses, [me]: updated } }));
      },
      setDefaultAddress(id) {
        const me = get().session;
        set((s) => ({ addresses: { ...s.addresses, [me]: (s.addresses[me] ?? []).map((a) => ({ ...a, isDefault: a.id === id })) } }));
      },
      removeAddress(id) {
        const me = get().session;
        set((s) => ({ addresses: { ...s.addresses, [me]: (s.addresses[me] ?? []).filter((a) => a.id !== id) } }));
      },
      setDefaultPayment(code) {
        const me = get().session;
        set((s) => ({ payments: { ...s.payments, [me]: code } }));
      },

      // 주문서 만들기 (POST /order/v2/proceed-to-checkout)
      // 주문서는 ID로 저장한다: 서버의 실행기가 만든 주문서를 사장님 기기에서 열기 위해서다.
      // items 를 주면 장바구니를 거치지 않고 그 상품 · 수량만 주문한다 (상품 상세의 [구매하기]).
      //   items: [{ dealNo, quantity }]. 이때 장바구니는 읽지도 바꾸지도 않는다 (source = DIRECT).
      // items 가 없으면 장바구니에서 고른 상품을 주문한다 (source = CART).
      // 같은 계정의 결제 안 된 이전 주문서는 만료시킨다 (lib/checkout.js, #516). 계정당 결제할 수 있는 주문서는 하나다.
      // 줄마다 판매자 이름 · 도착 예정일을 주문서를 만든 시각으로 고정해 둔다 (실행기가 승인 범위와 대조한다).
      proceedToCheckout({ returnUrl, items: direct } = {}) {
        syncFromOtherTabs();
        const me = get().session;
        if (!me) return { ok: false, code: 'LOGIN_REQUIRED' };
        const address = (get().addresses[me] ?? []).find((a) => a.isDefault);
        if (!address) return { ok: false, code: 'ADDRESS_REQUIRED', message: '배송지를 입력해주세요' };
        let lines;
        if (direct) {
          if (direct.some((d) => !getDeal(d.dealNo) || !isValidQuantity(d.quantity, maxOf(d.dealNo)))) {
            return { ok: false, code: 'INVALID_QUANTITY', message: '수량을 다시 확인해주세요' };
          }
          lines = cartLines(direct.map((d) => ({ dealNo: d.dealNo, quantity: d.quantity, selected: true })));
          if (lines.some((l) => l.unavailable)) return { ok: false, code: 'SOLD_OUT', message: '품절된 상품이 있어요' };
        } else {
          lines = cartLines(get().carts[me] ?? []).filter((l) => l.selected && !l.unavailable);
        }
        if (lines.length === 0) return { ok: false, code: 'EMPTY', message: '상품을 선택해주세요' };
        const id = randomId('CK');
        const now = Date.now();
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
          expectedDeliveryDate: expectedDeliveryDate(l.product, now),
        }));
        const checkout = {
          id,
          memberId: me,
          status: 'OPEN',
          source: direct ? 'DIRECT' : 'CART',
          items,
          addressId: address.id,
          amounts: calcAmounts(items),
          createdAt: new Date(now).toISOString(),
          expiresAt: new Date(now + CHECKOUT_TTL_MS).toISOString(),
          returnUrl: returnUrl ?? null,
        };
        set((s) => {
          const expired = expireUnpaidCheckouts(s.checkouts, s.orders, me);
          return { checkouts: { ...expired.checkouts, [id]: checkout }, orders: expired.orders };
        });
        return { ok: true, checkoutId: id };
      },

      // 주문 만들기 (POST /order/v2/place-order) → 결제 대기
      placeOrder(checkoutId, paymentMethod) {
        syncFromOtherTabs();
        const ck = get().checkouts[checkoutId];
        if (!ck || ck.status !== 'OPEN') return { ok: false, message: '주문서를 다시 확인해주세요.' };
        if (new Date(ck.expiresAt) < new Date()) return { ok: false, code: 'EXPIRED' };
        const address = (get().addresses[ck.memberId] ?? []).find((a) => a.id === ck.addressId);
        const no = orderNo();
        const order = {
          orderNo: no,
          checkoutId,
          memberId: ck.memberId,
          items: ck.items,
          amounts: ck.amounts,
          paymentMethod,
          address,
          orderStatus: 'ORDERED',
          paymentStatus: 'PENDING',
          orderedAt: new Date().toISOString(),
          paidAt: null,
        };
        set((s) => ({
          orders: [order, ...s.orders],
          checkouts: { ...s.checkouts, [checkoutId]: { ...ck, status: 'PLACED', orderNo: no } },
          payments: { ...s.payments, [ck.memberId]: paymentMethod },
        }));
        return { ok: true, orderNo: no };
      },

      // 결제 완료 · 취소 (POST /order/v1/payment-complete · payment-cancel)
      completePayment(no) {
        syncFromOtherTabs();
        const order = get().orders.find((o) => o.orderNo === no);
        if (!order || order.paymentStatus !== 'PENDING') return { ok: false };
        // 장바구니에서 주문한 경우에만, 결제한 수량만큼 장바구니에서 뺀다. [구매하기]는 장바구니를 건드리지 않는다.
        const fromCart = get().checkouts[order.checkoutId]?.source !== 'DIRECT';
        set((s) => ({
          orders: s.orders.map((o) => (o.orderNo === no ? { ...o, paymentStatus: 'PAID', paidAt: new Date().toISOString() } : o)),
          ...(fromCart ? { carts: { ...s.carts, [order.memberId]: subtractLines(s.carts[order.memberId] ?? [], order.items) } } : {}),
        }));
        return { ok: true };
      },
      cancelPayment(no) {
        syncFromOtherTabs();
        const order = get().orders.find((o) => o.orderNo === no);
        if (!order || order.paymentStatus !== 'PENDING') return { ok: false };
        set((s) => ({
          orders: s.orders.map((o) => (o.orderNo === no ? { ...o, paymentStatus: 'CANCELED', orderStatus: 'CANCELED' } : o)),
          checkouts: { ...s.checkouts, [order.checkoutId]: { ...s.checkouts[order.checkoutId], status: 'OPEN', orderNo: null } },
        }));
        return { ok: true, checkoutId: order.checkoutId };
      },
    }),
    {
      name: MALL.storageKey,
      storage: createJSONStorage(() => (typeof window === 'undefined' ? SERVER_STORAGE : window.localStorage)),
      partialize: (s) => {
        const { lastAdded, ...rest } = s;
        return rest;
      },
    },
  ),
);

// 다른 탭이 저장소를 바꾸면 이 탭도 다시 읽는다 (화면에 보이는 주문서 · 장바구니가 옛 상태로 남지 않게)
if (typeof window !== 'undefined') {
  window.addEventListener('storage', (e) => {
    if (e.key === MALL.storageKey) useMall.persist.rehydrate();
  });
}

export function useCartItems() {
  return useMall((s) => s.carts[s.session ?? GUEST]) ?? EMPTY;
}

const EMPTY = [];
