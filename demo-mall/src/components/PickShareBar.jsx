'use client';

import { useEffect, useState } from 'react';
import { MALL_ID } from '@/mall/config';
import { clearPick, loadPick, pickShareHref } from '@/lib/pick';
import { num } from '@/lib/format';

// 상품 상세 아래 고정 막대: 난소공에서 상품을 고르러 왔을 때만 보인다. [공유]를 누르면 이 상품을 들고 난소공으로 돌아간다
export default function PickShareBar({ product }) {
  const [pick, setPick] = useState(null);
  const deals = product.dealProducts;
  const [dealNo, setDealNo] = useState(deals[0]?.no ?? '');
  useEffect(() => setPick(loadPick()), []);
  if (!pick) return null;

  const share = () => {
    const deal = deals.find((d) => d.no === dealNo) ?? deals[0];
    clearPick();
    window.location.assign(pickShareHref(pick.returnUrl, { mallKey: MALL_ID, product, deal }));
  };

  return (
    <>
      <div aria-hidden="true" className="h-24" />
      <div className="fixed inset-x-0 bottom-0 z-40 border-t border-line bg-white/95 px-4 py-3 shadow-[0_-4px_16px_rgba(0,0,0,0.06)] backdrop-blur">
        <div className="mx-auto flex max-w-[1050px] flex-wrap items-center gap-2">
          <p className="min-w-0 flex-1 basis-full truncate text-[13px] text-ink-2 sm:basis-auto">
            {product.seller?.name} · {product.name}
          </p>
          {deals.length > 1 && (
            <select
              aria-label="공유할 옵션"
              value={dealNo}
              onChange={(e) => setDealNo(e.target.value)}
              className="field h-12 min-w-0 flex-1 sm:w-56 sm:flex-none"
            >
              {deals.map((d) => <option key={d.no} value={d.no}>{d.optionName} ({num(d.salesPrice)}원)</option>)}
            </select>
          )}
          <a href={pick.returnUrl} onClick={clearPick} className="btn h-12 border border-line px-4 text-[14px]">취소</a>
          <button type="button" onClick={share} className="btn btn-primary h-12 flex-1 px-6 text-[15px] sm:flex-none">
            공유
          </button>
        </div>
      </div>
    </>
  );
}
