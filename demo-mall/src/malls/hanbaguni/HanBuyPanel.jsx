'use client';

import { usePathname, useRouter } from 'next/navigation';
import { useState } from 'react';
import QuantityStepper from '@/components/QuantityStepper';
import { IconChevron } from '@/components/Icons';
import { useMall, useMallReady } from '@/lib/store';
import { num } from '@/lib/format';

export default function HanBuyPanel({ product }) {
  const router = useRouter();
  const pathname = usePathname();
  const addToCart = useMall((s) => s.addToCart);
  const ready = useMallReady();   // 로그인 상태를 받기 전에는 담기 · 구매하지 않는다 (#482)
  const proceedToCheckout = useMall((s) => s.proceedToCheckout);
  const deals = product.dealProducts;
  const single = deals.length === 1;
  const [picked, setPicked] = useState(single ? { [deals[0].no]: 1 } : {});
  const [message, setMessage] = useState('');
  const entries = Object.entries(picked).filter(([, q]) => q > 0);
  const count = entries.reduce((s, [, q]) => s + q, 0);
  const total = entries.reduce((s, [no, q]) => s + (deals.find((d) => d.no === no)?.salesPrice ?? 0) * q, 0);

  const need = () => {
    if (entries.length === 0) {
      setMessage('옵션을 선택해주세요');
      return false;
    }
    setMessage('');
    return true;
  };

  return (
    <div className="mt-5 rounded-[10px] border border-line p-4">
      {!single && (
        <div className="relative mb-3">
          <label htmlFor="hb-option" className="sr-only">옵션 선택</label>
          <IconChevron className="pointer-events-none absolute right-3 top-1/2 -translate-y-1/2" />
          <select
            id="hb-option"
            value=""
            disabled={product.isSoldOut}
            onChange={(e) => {
              const no = e.target.value;
              if (no && !picked[no]) setPicked((s) => ({ ...s, [no]: 1 }));
            }}
            className="field cursor-pointer appearance-none pr-10"
          >
            <option value="">옵션 선택</option>
            {deals.map((d) => <option key={d.no} value={d.no}>{d.optionName} ({num(d.salesPrice)}원)</option>)}
          </select>
        </div>
      )}
      <ul className="space-y-2">
        {entries.map(([no, q]) => {
          const d = deals.find((x) => x.no === no);
          return (
            <li key={no} className="flex items-center justify-between gap-3 rounded-[6px] bg-wash px-3 py-2.5">
              <span className="min-w-0 truncate text-[13px]">{d.optionName ?? '수량'}</span>
              <div className="flex items-center gap-3">
                <QuantityStepper value={q} max={product.maxEa} onChange={(v) => setPicked((s) => ({ ...s, [no]: v }))} label={d.optionName ? `${d.optionName} 수량` : '수량'} />
                <span className="num w-[78px] text-right text-[14px] font-bold">{num(d.salesPrice * q)}원</span>
              </div>
            </li>
          );
        })}
      </ul>
      <div className="mt-4 flex items-baseline justify-between">
        <span className="num text-[13px] text-ink-2">총 {count}개</span>
        <span className="num text-[24px] font-extrabold text-brand">{num(total)}<span className="text-[16px]">원</span></span>
      </div>
      {product.isSoldOut ? (
        <button type="button" disabled className="btn btn-primary mt-4 h-[52px] w-full">품절</button>
      ) : (
        <div className="mt-4 grid grid-cols-2 gap-2">
          <button
            type="button"
            disabled={!ready}
            className="btn h-[52px] border border-brand bg-white text-brand hover:bg-brand-tint"
            onClick={() => {
              if (!need()) return;
              entries.forEach(([no, q]) => addToCart(no, q));
            }}
          >
            장바구니
          </button>
          <button
            type="button"
            disabled={!ready}
            className="btn btn-primary h-[52px]"
            onClick={async () => {
              if (!need()) return;
              if (!useMall.getState().session) {
                router.push(`/member/login?internalUrl=${encodeURIComponent(pathname)}`);
                return;
              }
              // 장바구니를 거치지 않고 지금 고른 상품 · 수량만 주문서로 (장바구니에 담아 둔 수량은 그대로)
              const res = await proceedToCheckout({ items: entries.map(([no, q]) => ({ dealNo: no, quantity: q })) });
              if (!res.ok) {
                setMessage(res.message ?? '주문할 수 없어요');
                return;
              }
              router.push(`/order/checkout/${res.checkoutId}`);
            }}
          >
            구매하기
          </button>
        </div>
      )}
      {message && <p role="alert" className="mt-3 text-center text-[13px] text-sale">{message}</p>}
    </div>
  );
}
