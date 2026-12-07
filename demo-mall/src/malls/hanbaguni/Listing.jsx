import Link from 'next/link';
import PackShot from '@/components/PackShot';
import { shippingText } from '@/data/products';
import { num } from '@/lib/format';
import { cardAttrs } from '@/lib/facts';

export function Stars({ rating, count, buys }) {
  return (
    <p className="flex items-center gap-1 text-[12px] text-ink-3">
      <span aria-hidden="true" className="text-[#f5a623]">★</span>
      <span className="num font-semibold text-ink-2">{rating.toFixed(1)}</span>
      <span className="num">({num(count)})</span>
      {buys !== undefined && <span className="num">· 구매 {num(buys)}</span>}
    </p>
  );
}

export function Badge({ product }) {
  if (product.isAd) return <span className="rounded-[3px] bg-[#8a8a8a] px-1.5 py-0.5 text-[11px] font-bold text-white">광고</span>;
  if (product.sales > 8000) return <span className="num rounded-[3px] bg-dawn px-1.5 py-0.5 text-[11px] font-bold text-white">구매 {Math.floor(product.sales / 100) * 100}+</span>;
  if (product.discountRate >= 15) return <span className="rounded-[3px] bg-brand px-1.5 py-0.5 text-[11px] font-bold text-white">특가</span>;
  return null;
}

function PriceLine({ product, big = false }) {
  const s = product.seller;
  const free = s.fee === 0 || s.freeMin === 0;
  return (
    <div>
      {product.discountRate > 0 && <p className="num text-[12px] text-ink-3 line-through">{num(product.basePrice)}원</p>}
      <p className="flex flex-wrap items-baseline gap-x-1.5">
        {product.discountRate > 0 && <span className={`num font-extrabold text-sale ${big ? 'text-[20px]' : 'text-[17px]'}`}>{product.discountRate}%</span>}
        <span className={`num font-extrabold text-ink ${big ? 'text-[20px]' : 'text-[17px]'}`}>{num(product.salesPrice)}<span className="text-[14px] font-bold">원</span></span>
        <span className="num text-[12px] text-ink-3">{product.unitPriceText}</span>
        <span className={`text-[12px] ${free ? 'text-ink-2' : 'text-ink-3'}`}>{free ? '무료배송' : `배송비 ${num(s.fee)}원`}</span>
      </p>
    </div>
  );
}

// 검색 결과 목록형 한 줄 (11번가식: 이미지 · 정보 · 판매자 기둥)
export function ListingRow({ product }) {
  const href = `/goods/${product.no}`;
  return (
    <article aria-label={product.name} {...cardAttrs(product)} className="flex gap-4 border-b border-line-soft py-5 sm:gap-6">
      <Link href={href} className="relative w-[112px] shrink-0 overflow-hidden rounded-[6px] sm:w-[148px]">
        <PackShot product={product} soldOut={product.isSoldOut} />
        <span className="absolute left-1.5 top-1.5"><Badge product={product} /></span>
      </Link>
      <div className="min-w-0 flex-1">
        <p className="text-[13px] font-bold text-ink">{product.brand}</p>
        <h3 className="mt-0.5 text-[15px] leading-snug text-ink">
          <Link href={href} className="hover:underline">{product.name}</Link>
        </h3>
        <div className="mt-2"><PriceLine product={product} /></div>
        <div className="mt-1.5"><Stars rating={product.rating} count={product.reviewCount} buys={product.sales} /></div>
        <ul className="mt-2 flex flex-wrap gap-1">
          {product.seller.fast && <li className="rounded-[3px] border border-dawn/40 px-1.5 py-0.5 text-[11px] font-semibold text-dawn">{product.seller.arrival}</li>}
          <li className="rounded-[3px] border border-line px-1.5 py-0.5 text-[11px] text-ink-2">{shippingText(product.seller)}</li>
        </ul>
        {product.shortDescription && (
          <p className="mt-2 text-[12px] text-ink-3"><span className="font-semibold text-[#7a5af8]">✦ 한줄요약</span> {product.shortDescription}</p>
        )}
      </div>
      <div className="hidden w-[150px] shrink-0 border-l border-line-soft pl-5 text-[12px] md:block">
        <p className="font-medium text-ink-2">{product.seller.name}</p>
        {product.seller.official && <p className="mt-1 font-semibold text-brand">직영 판매</p>}
        <p className="num mt-1 text-ink-3">판매만족 {product.seller.satisfaction}%</p>
        {!product.seller.fast && <p className="mt-1 text-ink-3">{product.seller.arrival}</p>}
      </div>
    </article>
  );
}

// 카드형 (메인 · 광고 줄)
export function ListingCard({ product, compact = false }) {
  const href = `/goods/${product.no}`;
  return (
    <article aria-label={product.name} {...cardAttrs(product)} className="h-full overflow-hidden rounded-[8px] bg-white shadow-[0_2px_10px_-2px_rgba(0,0,0,.06),0_0_1px_rgba(0,0,0,.28)]">
      <Link href={href} className="relative block">
        <PackShot product={product} soldOut={product.isSoldOut} />
        <span className="absolute left-2 top-2"><Badge product={product} /></span>
      </Link>
      <div className="p-3.5">
        {!compact && <p className="truncate text-[12px] text-ink-3">{product.seller.name}</p>}
        <h3 className="mt-0.5 line-clamp-2 min-h-[2.8em] text-[14px] leading-snug">
          <Link href={href} className="hover:underline">{product.name}</Link>
        </h3>
        <div className="mt-1.5"><PriceLine product={product} /></div>
        <div className="mt-1"><Stars rating={product.rating} count={product.reviewCount} /></div>
        {product.seller.fast && <p className="mt-1.5 text-[12px] font-semibold text-dawn">{product.seller.arrival}</p>}
      </div>
    </article>
  );
}
