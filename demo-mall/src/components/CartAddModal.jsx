'use client';

import { useState } from 'react';
import Modal from './Modal';
import QuantityStepper from './QuantityStepper';
import { useMall, useMallReady } from '@/lib/store';
import { num } from '@/lib/format';

export default function CartAddModal({ product, open, onClose }) {
  const addToCart = useMall((s) => s.addToCart);
  const ready = useMallReady();   // 로그인 상태를 받기 전에는 담지 않는다 (#482)
  const deals = product.dealProducts;
  const [qty, setQty] = useState(Object.fromEntries(deals.map((d) => [d.no, deals.length === 1 ? 1 : 0])));
  const total = deals.reduce((s, d) => s + d.salesPrice * (qty[d.no] ?? 0), 0);
  const picked = deals.filter((d) => (qty[d.no] ?? 0) > 0);

  return (
    <Modal open={open} onClose={onClose} labelledBy={`cart-add-${product.no}`}>
      <div className="p-6 pb-5">
        <h2 id={`cart-add-${product.no}`} className="text-[16px] font-medium leading-snug">{product.name}</h2>
        <ul className="mt-4 divide-y divide-line-soft border-y border-line-soft">
          {deals.map((d) => (
            <li key={d.no} className="flex items-center justify-between gap-3 py-4">
              <div className="min-w-0">
                <p className="text-[14px]">{d.optionName ?? product.name.replace(/^\[[^\]]+\]\s*/, '')}</p>
                <p className="mt-1 text-[14px] font-semibold">
                  {num(d.salesPrice)}원
                  {product.discountRate > 0 && <span className="ml-1.5 text-[13px] font-normal text-ink-3 line-through">{num(d.basePrice)}원</span>}
                </p>
              </div>
              <QuantityStepper
                value={qty[d.no] ?? 0}
                min={deals.length === 1 ? 1 : 0}
                max={product.maxEa}
                label={d.optionName ? `${d.optionName} 수량` : '수량'}
                onChange={(v) => setQty((s) => ({ ...s, [d.no]: v }))}
              />
            </li>
          ))}
        </ul>
        <div className="flex items-baseline justify-between pt-5">
          <span className="text-[16px] font-semibold">합계</span>
          <span className="text-[20px] font-bold">{num(total)}원</span>
        </div>
      </div>
      <div className="grid grid-cols-2 gap-2 px-5 pb-5">
        <button type="button" className="btn btn-line h-[52px]" onClick={onClose}>취소</button>
        <button
          type="button"
          className="btn btn-primary h-[52px]"
          disabled={!ready || picked.length === 0}
          onClick={() => {
            picked.forEach((d) => addToCart(d.no, qty[d.no]));
            onClose();
          }}
        >
          장바구니 담기
        </button>
      </div>
    </Modal>
  );
}
