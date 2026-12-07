'use client';

// 쇼핑몰 화면 상태 (#482). 회원 · 장바구니 · 배송지 · 결제수단 · 주문서 · 주문은 서버 DB 에 있고(/api/*),
// 여기에는 화면에 그릴 지금 계정 값만 둔다. 그래서 서버의 실행기(Playwright)가 만든 주문서 링크를 사장님 기기에서 열 수 있다.
// 함수 이름은 컬리 API 흐름(add → proceed-to-checkout → place-order → payment-complete)에 맞췄다.
// 비로그인 장바구니만 이 브라우저(localStorage)에 두고, 로그인하면 계정 장바구니에 합친다.
// 주문서 · 주문은 화면이 그때그때 읽는다 (fetchCheckout · fetchOrder · fetchOrders).

import { create } from 'zustand';
import { persist, createJSONStorage } from 'zustand/middleware';
import { DEFAULT_MAX_EA, getDeal } from '@/data/products';
import { MALL } from '@/mall/config';
import { applyCartOp } from '@/lib/cart';

export { calcAmounts, cartLines, sellerSubtotals } from '@/lib/lines';

const GUEST = '__guest';
const maxOf = (dealNo) => getDeal(dealNo)?.product.maxEa ?? DEFAULT_MAX_EA;
const SERVER_STORAGE = { getItem: () => null, setItem: () => {}, removeItem: () => {} };
const GUEST_KEY = `${MALL.storageKey}:guest-cart`;

async function call(path, { method = 'GET', body, keepalive = false } = {}) {
  try {
    const res = await fetch(path, {
      method,
      headers: body ? { 'Content-Type': 'application/json' } : undefined,
      body: body ? JSON.stringify(body) : undefined,
      cache: 'no-store',
      credentials: 'same-origin',
      keepalive,
    });
    const data = await res.json().catch(() => null);
    return { status: res.status, ok: res.ok, data: data ?? {} };
  } catch {
    return { status: 0, ok: false, data: {} };
  }
}

const NETWORK_MESSAGE = '잠시 후 다시 시도해주세요.';

// 보내는 중(줄 서 있는 것 포함)인 계정 장바구니 조작. 주문서를 만들기 전에 모두 끝나기를 기다린다
const pendingCart = new Set();
// 첫 로그인 상태(/api/me) 받기. 담기 · 구매 버튼은 받기 전까지 비활성이다 (useMallReady):
// 새로 연 화면에서 받기 전에 담으면 비로그인 장바구니로 가거나, 곧바로 화면을 옮기면 사라지기 때문이다
let firstLoad = Promise.resolve();

export const useMall = create(
  persist(
    (set, get) => ({
      ready: false,          // 첫 /api/me 응답을 받았는지. 받기 전에는 로그인 상태를 모른다
      session: null,         // 로그인 아이디
      members: {},           // { [loginId]: { loginId, name, phone, email } } (지금 계정만)
      addresses: {},         // { [loginId]: [...] }
      payments: {},          // { [loginId]: 기본 결제수단 코드 }
      carts: {},             // { [GUEST]: 이 브라우저, [loginId]: 서버 }

      // 서버가 준 로그인 상태를 반영한다
      applyMe(me) {
        if (!me?.session) {
          set({ ready: true, session: null });
          return;
        }
        const id = me.session;
        set((s) => ({
          ready: true,
          session: id,
          members: { [id]: me.member },
          addresses: { [id]: me.addresses ?? [] },
          payments: { [id]: me.payment ?? null },
          carts: { [GUEST]: s.carts[GUEST] ?? [], [id]: me.cart ?? [] },
        }));
      },
      async refresh() {
        const r = await call('/api/me');
        if (r.ok) get().applyMe(r.data);
        else set({ ready: true });
      },

      // 로그인 · 회원
      async login(loginId, password) {
        const r = await call('/api/session', { method: 'POST', body: { loginId, password, guestCart: get().carts[GUEST] ?? [] } });
        if (!r.ok) return { ok: false, message: r.data.message ?? NETWORK_MESSAGE };
        get().applyMe(r.data);
        set((s) => ({ carts: { ...s.carts, [GUEST]: [] } }));
        return { ok: true };
      },
      async logout() {
        await call('/api/session', { method: 'DELETE' });
        set({ session: null, members: {}, addresses: {}, payments: {} });
      },
      // 가입하면 바로 로그인된다
      async signup(form) {
        const r = await call('/api/members', { method: 'POST', body: { ...form, guestCart: get().carts[GUEST] ?? [] } });
        if (!r.ok) return { ok: false, message: r.data.message ?? NETWORK_MESSAGE };
        get().applyMe(r.data);
        set((s) => ({ carts: { ...s.carts, [GUEST]: [] } }));
        return { ok: true };
      },

      // 장바구니 (POST /external-cart/v2/add · change). 화면을 먼저 바꾸고, 계정이면 조작 하나를 서버에 보낸다.
      // keepalive: 담자마자 다른 화면으로 넘어가도(실행기의 주소 열기 등) 요청이 끝까지 간다
      changeCart(op) {
        const me = get().session;
        const key = me ?? GUEST;
        set((s) => ({ carts: { ...s.carts, [key]: applyCartOp(s.carts[key] ?? [], op, maxOf) } }));
        if (!me) return;
        // 담기는 더하기라 도착 순서와 상관없어 바로 보낸다 (곧바로 화면을 옮겨도 요청이 나가야 한다).
        // 수량 · 선택 · 삭제는 "이 값으로 바꾸기"라 늦게 도착한 이전 값이 이기지 않도록, 앞 요청이 모두 끝난 뒤 보낸다
        const post = () => call('/api/cart', { method: 'POST', body: op, keepalive: true });
        const request = op.type === 'add' ? post() : Promise.allSettled([...pendingCart]).then(post);
        const sent = request.then(async (r) => {
          pendingCart.delete(sent);
          if (!r.ok) await get().refresh();
          else if (pendingCart.size === 0 && get().session === me) set((s) => ({ carts: { ...s.carts, [me]: r.data.cart } }));
        });
        pendingCart.add(sent);
      },
      addToCart(dealNo, quantity) {
        const merged = (get().carts[get().session ?? GUEST] ?? []).some((x) => x.dealNo === dealNo);
        get().changeCart({ type: 'add', dealNo, quantity });
        set({ lastAdded: { dealNo, at: Date.now(), merged } });
      },
      changeQuantity(dealNo, quantity) {
        get().changeCart({ type: 'quantity', dealNo, quantity });
      },
      toggleSelect(dealNos, selected) {
        get().changeCart({ type: 'select', dealNos, selected });
      },
      removeFromCart(dealNos) {
        get().changeCart({ type: 'remove', dealNos });
      },

      // 배송지 · 결제수단 (계정에 저장된 값). 서버가 확인한 목록으로 다시 바꾼다
      async setAddresses(list) {
        const me = get().session;
        set((s) => ({ addresses: { ...s.addresses, [me]: list } }));
        const r = await call('/api/addresses', { method: 'PUT', body: { addresses: list } });
        if (r.ok) set((s) => ({ addresses: { ...s.addresses, [me]: r.data.addresses } }));
        else await get().refresh();
      },
      saveAddress(address) {
        const list = [...(get().addresses[get().session] ?? [])];
        const exists = address.id && list.some((a) => a.id === address.id);
        let updated = exists ? list.map((a) => (a.id === address.id ? address : a)) : [...list, address];
        const next = exists ? address : updated[updated.length - 1];
        if (address.isDefault || list.length === 0) updated = updated.map((a) => ({ ...a, isDefault: a === next }));
        return get().setAddresses(updated);
      },
      setDefaultAddress(id) {
        return get().setAddresses((get().addresses[get().session] ?? []).map((a) => ({ ...a, isDefault: a.id === id })));
      },
      removeAddress(id) {
        return get().setAddresses((get().addresses[get().session] ?? []).filter((a) => a.id !== id));
      },
      async setDefaultPayment(code) {
        const me = get().session;
        set((s) => ({ payments: { ...s.payments, [me]: code } }));
        const r = await call('/api/payment', { method: 'PUT', body: { code } });
        if (!r.ok) await get().refresh();
      },

      // 주문서 만들기 (POST /order/v2/proceed-to-checkout). items 를 주면 그 상품 · 수량만(상품 상세 [구매하기])
      async proceedToCheckout({ items } = {}) {
        await firstLoad;
        if (!get().session) return { ok: false, code: 'LOGIN_REQUIRED' };
        while (pendingCart.size) await Promise.all([...pendingCart]);
        const r = await call('/api/checkouts', { method: 'POST', body: items ? { items } : {} });
        if (!r.ok) return { ok: false, code: r.data.code, message: r.data.message ?? NETWORK_MESSAGE };
        return { ok: true, checkoutId: r.data.checkoutId };
      },

      // 주문 만들기 (POST /order/v2/place-order) → 결제 대기
      async placeOrder(checkoutId, paymentMethod) {
        const r = await call(`/api/checkouts/${encodeURIComponent(checkoutId)}/order`, { method: 'POST', body: { paymentMethod } });
        if (!r.ok) return { ok: false, code: r.data.code, message: '주문서를 다시 확인해주세요.' };
        set((s) => ({ payments: { ...s.payments, [s.session]: paymentMethod } }));
        return { ok: true, orderNo: r.data.orderNo };
      },

      // 결제 완료 · 취소 (POST /order/v1/payment-complete · payment-cancel)
      async completePayment(no) {
        const r = await call(`/api/orders/${encodeURIComponent(no)}/payment`, { method: 'POST', body: { action: 'complete' } });
        if (r.ok) await get().refresh();     // 장바구니에서 결제한 수량이 빠졌다
        return r.ok ? { ok: true } : { ok: false, code: r.data.code };
      },
      async cancelPayment(no) {
        const r = await call(`/api/orders/${encodeURIComponent(no)}/payment`, { method: 'POST', body: { action: 'cancel' } });
        return r.ok ? { ok: true, checkoutId: r.data.checkoutId } : { ok: false };
      },
    }),
    {
      name: GUEST_KEY,
      storage: createJSONStorage(() => (typeof window === 'undefined' ? SERVER_STORAGE : window.localStorage)),
      partialize: (s) => ({ carts: { [GUEST]: s.carts[GUEST] ?? [] } }),
      // 저장소에서는 비로그인 장바구니만 되살린다 (계정 장바구니를 덮지 않게)
      merge: (persisted, current) => ({ ...current, carts: { ...current.carts, [GUEST]: persisted?.carts?.[GUEST] ?? [] } }),
    },
  ),
);

/** 주문서 하나. { status: 200 | 401 | 403 | 404 | 0, data } */
export const fetchCheckout = (id) => call(`/api/checkouts/${encodeURIComponent(id)}`);
/** 주문 하나 (결제 · 완료 화면). data: { order, memberName, returnUrl } */
export const fetchOrder = (no) => call(`/api/orders/${encodeURIComponent(no)}`);
/** 주문 내역 (최근 주문부터). data: { orders } */
export const fetchOrders = () => call('/api/orders');

if (typeof window !== 'undefined') {
  // 예전(#482 전) 브라우저 저장소의 전체 상태는 지운다 (가입 정보가 들어 있었다)
  try {
    window.localStorage.removeItem(MALL.storageKey);
  } catch {
    // 저장소를 못 쓰는 브라우저
  }
  // 다른 탭이 비로그인 장바구니를 바꾸면 이 탭도 다시 읽는다
  window.addEventListener('storage', (e) => {
    if (e.key === GUEST_KEY) useMall.persist.rehydrate();
  });
  firstLoad = useMall.getState().refresh();
}

/** 첫 로그인 상태를 받았는지. 받기 전에는 로그인 · 장바구니 화면을 그리지 않는다 */
export function useMallReady() {
  return useMall((s) => s.ready);
}

export function useCartItems() {
  return useMall((s) => s.carts[s.session ?? GUEST]) ?? EMPTY;
}

const EMPTY = [];
