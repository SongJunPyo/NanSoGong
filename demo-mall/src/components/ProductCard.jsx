'use client';

import Link from 'next/link';
import { useState } from 'react';
import PackShot from './PackShot';
import Price from './Price';
import CartAddModal from './CartAddModal';
import { IconCart } from './Icons';
import { DELIVERY } from '@/data/products';
import { num } from '@/lib/format';
import { cardAttrs } from '@/lib/facts';

export default function ProductCard({ product }) {
  const [open, setOpen] = useState(false);
  return (
    <article className="group min-w-0" aria-label={product.name} {...cardAttrs(product)}>
      <Link href={`/goods/${product.no}`} className="block overflow-hidden rounded-[4px]">
        <div className="transition-transform duration-300 group-hover:scale-[1.03]">
          <PackShot product={product} soldOut={product.isSoldOut} />
        </div>
      </Link>
      <button
        type="button"
        disabled={product.isSoldOut}
        onClick={() => setOpen(true)}
        className="mt-2 flex h-9 w-full items-center justify-center gap-1 rounded-[4px] border border-line text-[14px] font-medium text-ink hover:border-brand hover:text-brand disabled:text-ink-3 disabled:hover:border-line"
        aria-label={`${product.name} 장바구니 담기`}
      >
        <IconCart width="18" height="18" />
        {product.isSoldOut ? '품절' : '담기'}
      </button>
      <Link href={`/goods/${product.no}`} className="mt-3 block">
        <p className={`text-[13px] ${product.delivery === 'DAWN' ? 'text-dawn' : 'text-ink-3'}`}>{DELIVERY[product.delivery].label}</p>
        <h3 className="mt-1 line-clamp-2 text-[16px] leading-[1.45]">{product.name}</h3>
        {product.shortDescription && <p className="mt-1 truncate text-[13px] text-ink-3">{product.shortDescription}</p>}
        <div className="mt-2"><Price product={product} /></div>
        <p className="mt-1.5 text-[12px] text-ink-3">{product.unitPriceText}</p>
        <p className="mt-2 text-[12px] text-ink-3">후기 {product.reviewCount > 9999 ? '9,999+' : num(product.reviewCount)}</p>
      </Link>
      {open && <CartAddModal product={product} open={open} onClose={() => setOpen(false)} />}
    </article>
  );
}
