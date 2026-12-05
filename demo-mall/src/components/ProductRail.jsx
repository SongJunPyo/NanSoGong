'use client';

import { useRef } from 'react';
import ProductCard from './ProductCard';
import { IconChevron } from './Icons';

export default function ProductRail({ products, label }) {
  const ref = useRef(null);
  const scroll = (d) => {
    const el = ref.current;
    if (el) el.scrollBy({ left: d * el.clientWidth, behavior: 'smooth' });
  };
  return (
    <div className="relative">
      <ul
        ref={ref}
        aria-label={label}
        className="flex snap-x snap-mandatory gap-[18px] overflow-x-auto pb-2 [scrollbar-width:none] [&::-webkit-scrollbar]:hidden"
      >
        {products.map((p) => (
          <li key={p.no} className="w-[44%] shrink-0 snap-start sm:w-[calc((100%-54px)/4)]">
            <ProductCard product={p} />
          </li>
        ))}
      </ul>
      <button
        type="button"
        aria-label="이전 상품"
        onClick={() => scroll(-1)}
        className="absolute -left-6 top-[30%] hidden h-[52px] w-[52px] items-center justify-center rounded-full border border-line-soft bg-white text-ink shadow-[0_0_6px_rgba(0,0,0,.1)] lg:flex"
      >
        <IconChevron dir="left" />
      </button>
      <button
        type="button"
        aria-label="다음 상품"
        onClick={() => scroll(1)}
        className="absolute -right-6 top-[30%] hidden h-[52px] w-[52px] items-center justify-center rounded-full border border-line-soft bg-white text-ink shadow-[0_0_6px_rgba(0,0,0,.1)] lg:flex"
      >
        <IconChevron dir="right" />
      </button>
    </div>
  );
}
