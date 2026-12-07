'use client';

import { useState } from 'react';
import QuantityStepper from './QuantityStepper';
import { IconBell, IconChevron, IconHeart } from './Icons';
import { useMall, useMallReady } from '@/lib/store';
import { num } from '@/lib/format';
import { DEFAULT_MAX_EA } from '@/data/products';

// 상품 상세의 옵션 · 수량 · 장바구니 담기
export default function BuyBox({ product }) {
  const addToCart = useMall((s) => s.addToCart);
  const ready = useMallReady();   // 로그인 상태를 받기 전에는 담지 않는다 (계정 장바구니로 가게, #482)
  const deals = product.dealProducts;
  const single = deals.length === 1;
  const [picked, setPicked] = useState(single ? { [deals[0].no]: 1 } : {});
  const [notice, setNotice] = useState('');
  const total = Object.entries(picked).reduce((s, [no, q]) => s + (deals.find((d) => d.no === no)?.salesPrice ?? 0) * q, 0);

  const setQty = (no, q) => setPicked((s) => ({ ...s, [no]: q }));

  return (
    <div>
      {!single && (
        <div className="border-b border-line-soft py-4">
          <label htmlFor="deal-select" className="mb-2 block text-[14px] text-ink-2">상품선택</label>
          <div className="relative">
          <IconChevron className="pointer-events-none absolute right-3 top-1/2 -translate-y-1/2" />
          <select
            id="deal-select"
            className="field cursor-pointer appearance-none pr-10"
            value=""
            disabled={product.isSoldOut}
            onChange={(e) => {
              const no = e.target.value;
              if (no && !picked[no]) setQty(no, 1);
            }}
          >
            <option value="">상품을 선택해주세요</option>
            {deals.map((d) => (
              <option key={d.no} value={d.no}>{d.optionName} ({num(d.salesPrice)}원)</option>
            ))}
          </select>
          </div>
        </div>
      )}

      <ul>
        {Object.entries(picked).map(([no, q]) => {
          const d = deals.find((x) => x.no === no);
          return (
            <li key={no} className="mt-4 rounded-[4px] border border-line-soft bg-wash/60 px-4 py-4">
              <p className="text-[14px]">{d.optionName ?? product.name}</p>
              <div className="mt-3 flex items-center justify-between">
                <QuantityStepper value={q} max={product.maxEa} onChange={(v) => setQty(no, v)} label={d.optionName ? `${d.optionName} 수량` : '수량'} />
                <div className="flex items-center gap-3">
                  <span className="text-[15px] font-semibold">{num(d.salesPrice * q)}원</span>
                  {!single && (
                    <button
                      type="button"
                      aria-label={`${d.optionName} 선택 해제`}
                      onClick={() => setPicked((s) => Object.fromEntries(Object.entries(s).filter(([k]) => k !== no)))}
                      className="text-[18px] leading-none text-ink-3 hover:text-ink"
                    >
                      ×
                    </button>
                  )}
                </div>
              </div>
            </li>
          );
        })}
      </ul>

      <div className="flex items-baseline justify-end gap-2 pb-5 pt-7">
        <span className="text-[13px] font-medium">총 상품금액:</span>
        <span className="text-[32px] font-bold tracking-tight">{num(total)}</span>
        <span className="text-[20px] font-semibold">원</span>
      </div>
      {product.maxEa < DEFAULT_MAX_EA && <p className="-mt-3 pb-4 text-right text-[12px] text-ink-3">한 번에 최대 {product.maxEa}개까지 담을 수 있어요</p>}

      <div className="flex gap-2">
        <button type="button" aria-label="찜하기" className="flex h-14 w-14 shrink-0 items-center justify-center rounded-[3px] border border-line text-ink-3">
          <IconHeart />
        </button>
        <button type="button" aria-label="재입고 알림" className="flex h-14 w-14 shrink-0 items-center justify-center rounded-[3px] border border-line text-ink-3">
          <IconBell />
        </button>
        {product.isSoldOut ? (
          <button type="button" disabled className="btn btn-primary h-14 flex-1 rounded-[3px]">품절된 상품이에요</button>
        ) : (
          <button
            type="button"
            disabled={!ready}
            className="btn btn-primary h-14 flex-1 rounded-[3px]"
            onClick={() => {
              const entries = Object.entries(picked).filter(([, q]) => q > 0);
              if (entries.length === 0) {
                setNotice('상품을 선택해주세요');
                return;
              }
              entries.forEach(([no, q]) => addToCart(no, q));
              setNotice('');
            }}
          >
            장바구니 담기
          </button>
        )}
      </div>
      {notice && <p role="alert" className="mt-3 text-center text-[13px] text-sale">{notice}</p>}
    </div>
  );
}
