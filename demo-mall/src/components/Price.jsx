import { num } from '@/lib/format';

// 할인율(빨강) + 판매가(굵게) + 정가(취소선)
export default function Price({ product, size = 'card' }) {
  const big = size === 'detail';
  const discounted = product.discountRate > 0;
  return (
    <div>
      <p className={`flex items-baseline gap-1.5 ${big ? 'gap-2' : ''}`}>
        {discounted && (
          <span className={`font-bold text-sale ${big ? 'text-[28px]' : 'text-[16px]'}`}>{product.discountRate}%</span>
        )}
        <span className={`font-bold text-ink ${big ? 'text-[28px]' : 'text-[16px]'}`}>
          {num(product.salesPrice)}
          <span className={big ? 'ml-0.5 text-[18px] font-semibold' : 'font-bold'}>원</span>
        </span>
      </p>
      {discounted && (
        <p className={`text-ink-3 line-through ${big ? 'mt-1 text-[16px]' : 'text-[13px]'}`}>{num(product.basePrice)}원</p>
      )}
    </div>
  );
}
