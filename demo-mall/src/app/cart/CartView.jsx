'use client';

import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useState } from 'react';
import PackShot from '@/components/PackShot';
import QuantityStepper from '@/components/QuantityStepper';
import Modal from '@/components/Modal';
import { IconChevron, IconClose, IconPin } from '@/components/Icons';
import { STORAGE, FREE_DELIVERY_MIN, getSeller, shippingFee, shippingText } from '@/data/products';
import { IS_HANBAGUNI, MALL } from '@/mall/config';
import { useMall, useMallReady, useCartItems, cartLines, calcAmounts } from '@/lib/store';
import { num } from '@/lib/format';

const GROUP_ORDER = ['COLD', 'FROZEN', 'AMBIENT'];

function SelectBar({ lines, selectable }) {
  const toggleSelect = useMall((s) => s.toggleSelect);
  const removeFromCart = useMall((s) => s.removeFromCart);
  const selected = selectable.filter((l) => l.selected);
  const all = selectable.length > 0 && selected.length === selectable.length;
  return (
    <div className="flex items-center gap-4 border-b border-ink/80 py-4 text-[14px] font-medium">
      <label className="flex cursor-pointer items-center gap-2.5">
        <input
          type="checkbox"
          className="h-5 w-5"
          checked={all}
          onChange={(e) => toggleSelect(selectable.map((l) => l.dealNo), e.target.checked)}
        />
        전체선택 ({selected.length}/{lines.length})
      </label>
      <span aria-hidden="true" className="h-3 w-px bg-line" />
      <button
        type="button"
        disabled={selected.length === 0}
        onClick={() => {
          if (window.confirm('선택한 상품을 삭제하시겠습니까?')) removeFromCart(selected.map((l) => l.dealNo));
        }}
        className="disabled:text-ink-3"
      >
        선택삭제
      </button>
    </div>
  );
}

function CartRow({ line }) {
  const toggleSelect = useMall((s) => s.toggleSelect);
  const changeQuantity = useMall((s) => s.changeQuantity);
  const removeFromCart = useMall((s) => s.removeFromCart);
  const { product, deal } = line;
  return (
    <li className="flex items-center gap-4 py-5">
      <input
        type="checkbox"
        className="h-5 w-5 shrink-0"
        aria-label={`${product.name} 선택`}
        checked={line.selected && !line.unavailable}
        disabled={line.unavailable}
        onChange={(e) => toggleSelect([line.dealNo], e.target.checked)}
      />
      <Link href={`/goods/${product.no}`} className="w-[60px] shrink-0 overflow-hidden rounded-[3px]">
        <PackShot product={product} soldOut={line.unavailable} />
      </Link>
      <div className="flex min-w-0 flex-1 flex-col gap-3 sm:flex-row sm:items-center">
        <div className="min-w-0 flex-1">
          <Link href={`/goods/${product.no}`} className="line-clamp-2 text-[16px] leading-snug">{product.name}</Link>
          {deal.optionName && <p className="mt-1 text-[13px] text-ink-3">{deal.optionName}</p>}
          {line.unavailable && <p className="mt-1 text-[13px] text-sale">품절된 상품이에요</p>}
        </div>
        <div className="flex items-center justify-between gap-6 sm:justify-end">
          <QuantityStepper
            value={line.quantity}
            max={product.maxEa}
            onChange={(v) => changeQuantity(line.dealNo, v)}
            label={deal.optionName ? `${product.name} ${deal.optionName} 수량` : `${product.name} 수량`}
          />
          <div className="w-[110px] text-right">
            <p className="text-[16px] font-bold">{num(line.salesPrice * line.quantity)}원</p>
            {line.basePrice !== line.salesPrice && (
              <p className="text-[14px] text-ink-3 line-through">{num(line.basePrice * line.quantity)}원</p>
            )}
          </div>
        </div>
      </div>
      <button
        type="button"
        aria-label={`${product.name} 삭제`}
        onClick={() => removeFromCart([line.dealNo])}
        className="shrink-0 self-start p-1 text-[#ccc] hover:text-ink sm:self-center"
      >
        <IconClose />
      </button>
    </li>
  );
}

function Group({ storage, lines }) {
  const [open, setOpen] = useState(true);
  return (
    <section aria-label={`${STORAGE[storage].label} 상품`}>
      <h3>
        <button
          type="button"
          aria-expanded={open}
          onClick={() => setOpen((v) => !v)}
          className="flex w-full items-center justify-between py-4 text-[18px] font-medium"
        >
          <span className="flex items-center gap-2">
            <span aria-hidden="true" className={`h-2.5 w-2.5 rounded-full ${storage === 'COLD' ? 'bg-[#5BA2D0]' : storage === 'FROZEN' ? 'bg-dawn' : 'bg-[#D7A15C]'}`} />
            {STORAGE[storage].label} 상품
          </span>
          <IconChevron dir={open ? 'up' : 'down'} />
        </button>
      </h3>
      {open && <ul className="divide-y divide-line-soft border-b border-line-soft">{lines.map((l) => <CartRow key={l.dealNo} line={l} />)}</ul>}
    </section>
  );
}

// 한바구니: 판매자별 묶음 + 그 판매자의 배송비
function SellerGroup({ sellerId, lines }) {
  const seller = getSeller(sellerId);
  const sub = lines.filter((l) => l.selected && !l.unavailable).reduce((s, l) => s + l.salesPrice * l.quantity, 0);
  const fee = shippingFee(seller, sub);
  const toFree = seller.freeMin ? seller.freeMin - sub : 0;
  return (
    <section aria-label={`${seller.name} 상품`} className="mt-4 rounded-[10px] border border-line">
      <h3 className="flex flex-wrap items-baseline justify-between gap-2 border-b border-line-soft px-5 py-3.5">
        <span className="text-[16px] font-bold">{seller.name}</span>
        <span className="text-[12px] text-ink-3">{shippingText(seller)}</span>
      </h3>
      <ul className="divide-y divide-line-soft px-5">{lines.map((l) => <CartRow key={l.dealNo} line={l} />)}</ul>
      <p className="num border-t border-line-soft bg-wash px-5 py-3 text-right text-[13px] text-ink-2">
        상품 {num(sub)}원 + 배송비 {num(fee)}원
        {sub > 0 && fee > 0 && toFree > 0 && <span className="ml-2 font-semibold text-brand">{num(toFree)}원 더 담으면 무료배송</span>}
      </p>
    </section>
  );
}

function AddressBox({ loggedIn }) {
  const router = useRouter();
  const addresses = useMall((s) => (s.session ? s.addresses[s.session] : null)) ?? [];
  const setDefaultAddress = useMall((s) => s.setDefaultAddress);
  const current = addresses.find((a) => a.isDefault);
  const [open, setOpen] = useState(false);

  return (
    <div className="border border-line-soft p-6">
      <h3 className="flex items-center gap-1.5 text-[16px] font-medium"><IconPin width="22" height="22" />배송지</h3>
      {current ? (
        <>
          <p className="mt-3 text-[15px] leading-relaxed">{current.address1} {current.address2}</p>
          {MALL.showDawn && <p className="mt-1 text-[14px] text-dawn">새벽배송</p>}
          <button type="button" onClick={() => setOpen(true)} className="btn btn-outline mt-4 h-9 w-full text-[13px]">배송지 변경</button>
        </>
      ) : (
        <>
          <p className="mt-3 text-[15px] leading-relaxed">
            <span className="text-brand">배송지를 입력</span>하고 배송 유형을 확인해 보세요!
          </p>
          <button
            type="button"
            onClick={() => router.push(loggedIn ? '/mypage/address' : '/member/login?internalUrl=%2Fcart')}
            className="btn btn-outline mt-4 h-9 w-full text-[13px]"
          >
            주소 검색
          </button>
        </>
      )}

      <Modal open={open} onClose={() => setOpen(false)} labelledBy="addr-title" width="w-[460px]">
        <div className="p-6">
          <h2 id="addr-title" className="text-[18px] font-semibold">배송지 변경</h2>
          <ul className="mt-4 space-y-2">
            {addresses.map((a) => (
              <li key={a.id}>
                <label className={`flex cursor-pointer gap-3 rounded-md border p-4 ${a.isDefault ? 'border-brand bg-brand-tint/50' : 'border-line'}`}>
                  <input
                    type="radio"
                    name="cart-address"
                    className="mt-1 accent-[var(--color-brand)]"
                    checked={a.isDefault}
                    onChange={() => setDefaultAddress(a.id)}
                  />
                  <span>
                    <span className="block text-[14px] font-medium">{a.label}{a.isDefault && <span className="ml-2 rounded-full bg-wash px-2 py-0.5 text-[11px] text-ink-2">기본배송지</span>}</span>
                    <span className="mt-1 block text-[14px] text-ink-2">{a.address1} {a.address2}</span>
                  </span>
                </label>
              </li>
            ))}
          </ul>
          <div className="mt-5 grid grid-cols-2 gap-2">
            <Link href="/mypage/address" className="btn btn-line h-12 text-[14px]">배송지 관리</Link>
            <button type="button" className="btn btn-primary h-12 text-[14px]" onClick={() => setOpen(false)}>확인</button>
          </div>
        </div>
      </Modal>
    </div>
  );
}

export default function CartView() {
  const hydrated = useMallReady();
  const router = useRouter();
  const session = useMall((s) => s.session);
  const proceedToCheckout = useMall((s) => s.proceedToCheckout);
  const items = useCartItems();
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  if (!hydrated) return <div className="wrap"><h1 className="page-title">장바구니</h1></div>;

  const lines = cartLines(items);
  const selectable = lines.filter((l) => !l.unavailable);
  const chosen = selectable.filter((l) => l.selected);
  const amounts = calcAmounts(chosen);
  const loggedIn = Boolean(session);
  const toFree = FREE_DELIVERY_MIN - amounts.salesTotal;

  const order = async () => {
    if (!loggedIn) {
      router.push('/member/login?internalUrl=%2Fcart');
      return;
    }
    setBusy(true);
    const res = await proceedToCheckout();
    setBusy(false);
    if (!res.ok) {
      setError(res.message ?? '주문할 수 없어요. 장바구니를 다시 확인해주세요.');
      return;
    }
    router.push(`/order/checkout/${res.checkoutId}`);
  };

  return (
    <div className="wrap">
      <h1 className="page-title">장바구니</h1>
      {lines.length === 0 ? (
        <div className="border-t border-ink/80 py-32 text-center">
          <p className="text-[16px]">장바구니에 담긴 상품이 없어요</p>
          <Link href="/main" className="btn btn-outline mt-6 h-11 px-8 text-[14px]">쇼핑 계속하기</Link>
        </div>
      ) : (
        <div className="flex flex-col gap-8 lg:flex-row lg:items-start lg:gap-5">
          <div className="min-w-0 flex-1">
            <SelectBar lines={lines} selectable={selectable} />
            {IS_HANBAGUNI
              ? [...new Set(lines.map((l) => l.sellerId))].map((id) => (
                  <SellerGroup key={id} sellerId={id} lines={lines.filter((l) => l.sellerId === id)} />
                ))
              : GROUP_ORDER.map((st) => {
                  const g = lines.filter((l) => l.product.storage === st);
                  return g.length ? <Group key={st} storage={st} lines={g} /> : null;
                })}
          </div>

          <aside aria-label="결제 정보" className="w-full lg:sticky lg:top-[76px] lg:w-[284px] lg:shrink-0">
            <AddressBox loggedIn={loggedIn} />
            <dl className="border-x border-b border-line-soft bg-wash px-6 py-5 text-[16px]">
              <div className="flex justify-between py-1.5"><dt>상품금액</dt><dd>{num(amounts.productTotal)}원</dd></div>
              <div className="flex justify-between py-1.5"><dt>상품할인금액</dt><dd>{amounts.discount ? '-' : ''}{num(amounts.discount)}원</dd></div>
              <div className="flex justify-between py-1.5">
                <dt>배송비{IS_HANBAGUNI && amounts.sellerCount > 1 && <span className="text-[12px] text-ink-3"> (판매자 {amounts.sellerCount}곳)</span>}</dt>
                <dd>{amounts.deliveryFee ? '+' : ''}{num(amounts.deliveryFee)}원</dd>
              </div>
              {!IS_HANBAGUNI && amounts.salesTotal > 0 && toFree > 0 && (
                <p className="text-right text-[12px] text-brand">{num(toFree)}원 추가주문 시, 무료배송</p>
              )}
              <div className="mt-4 flex items-baseline justify-between border-t border-line pt-5">
                <dt>결제예정금액</dt>
                <dd><b className="text-[22px] font-bold">{num(amounts.total)}</b> 원</dd>
              </div>
            </dl>
            <button
              type="button"
              className="btn btn-primary mt-5 h-14 w-full"
              disabled={busy || (loggedIn && chosen.length === 0)}
              onClick={order}
            >
              {!loggedIn ? '로그인' : chosen.length === 0 ? '상품을 선택해주세요' : `${num(amounts.total)}원 주문하기`}
            </button>
            {error && <p role="alert" className="mt-3 text-center text-[13px] text-sale">{error}</p>}
            <ul className="mt-4 space-y-1 text-[12px] leading-relaxed text-ink-3">
              <li>· 쿠폰 · 적립금은 지원하지 않아요 (시연용)</li>
              <li>· [주문완료] 상태일 경우에만 주문 취소가 가능해요</li>
            </ul>
          </aside>
        </div>
      )}
    </div>
  );
}
