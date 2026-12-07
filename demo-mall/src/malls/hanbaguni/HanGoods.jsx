import Link from 'next/link';
import PackShot from '@/components/PackShot';
import HanBuyPanel from './HanBuyPanel';
import { Badge, Stars } from './Listing';
import { DEFAULT_MAX_EA, STORAGE, getOtherSellers, shippingText } from '@/data/products';
import { num } from '@/lib/format';

function InfoRow({ icon, children }) {
  return (
    <div className="flex items-start gap-3 border-b border-line-soft py-3.5 text-[14px]">
      <span aria-hidden="true" className="mt-0.5 flex h-5 w-5 shrink-0 items-center justify-center rounded-full border border-ink-3 text-[10px] font-bold text-ink-3">{icon}</span>
      <div className="min-w-0 flex-1">{children}</div>
    </div>
  );
}

export default function HanGoods({ product: p }) {
  const s = p.seller;
  const others = getOtherSellers(p);
  const point = Math.floor(p.salesPrice * 0.01);

  return (
    <div className="wrap">
      <div className="flex flex-wrap items-center justify-between gap-3 border-b border-line-soft py-4">
        <div className="flex flex-wrap items-baseline gap-x-3 gap-y-1">
          {s.official && <span className="rounded-[3px] bg-brand-tint px-1.5 py-0.5 text-[11px] font-bold text-brand">직영</span>}
          <Link href={`/search?sword=&seller=${s.id}`} className="text-[20px] font-extrabold hover:underline">{s.name}</Link>
          <span className="num text-[13px] text-ink-3">판매만족 {s.satisfaction}%</span>
          <span className="text-[13px] text-ink-3">{shippingText(s)}</span>
        </div>
        <Link href={`/search?sword=&seller=${s.id}`} className="rounded-full border border-line px-3.5 py-1.5 text-[12px] hover:border-ink">스토어 상품 보기</Link>
      </div>

      <p className="py-3 text-[12px] text-ink-3">
        <Link href="/main" className="hover:text-ink">홈</Link> &gt; <Link href={`/search?sword=&category=${encodeURIComponent(p.category)}`} className="hover:text-ink">{p.category}</Link>
      </p>

      <div className="flex flex-col gap-8 md:flex-row md:gap-10">
        <div className="md:w-[440px] md:shrink-0">
          <div className="relative overflow-hidden rounded-[10px] border border-line-soft">
            <PackShot product={p} soldOut={p.isSoldOut} />
            <span className="absolute left-3 top-3"><Badge product={p} /></span>
          </div>
        </div>

        <section aria-labelledby="hb-name" className="min-w-0 flex-1">
          <div className="flex flex-wrap items-center gap-2">
            {p.sales > 8000 && <span className="rounded-[3px] bg-brand px-1.5 py-0.5 text-[11px] font-bold text-white">{p.keyword} 베스트</span>}
            <Stars rating={p.rating} count={p.reviewCount} buys={p.sales} />
          </div>
          <h1 id="hb-name" className="mt-2 text-[22px] font-bold leading-snug tracking-[-0.02em]">{p.name}</h1>
          <p className="mt-1 text-[13px] text-ink-3">{p.shortDescription}</p>

          <div className="mt-5">
            {p.discountRate > 0 && <p className="num text-[14px] text-ink-3 line-through">{num(p.basePrice)}원</p>}
            <p className="flex items-baseline gap-2">
              {p.discountRate > 0 && <span className="num text-[30px] font-extrabold text-sale">{p.discountRate}%</span>}
              <span className="num text-[30px] font-extrabold">{num(p.salesPrice)}<span className="text-[20px]">원</span></span>
            </p>
            <p className="num mt-1 text-[13px] text-ink-2">{p.unitPriceText}</p>
          </div>

          <div className="mt-4 border-t border-line-soft">
            <InfoRow icon="P">최대 적립 포인트 <b className="num float-right font-bold">{num(point)}P</b></InfoRow>
            <InfoRow icon="배">
              <p className="font-semibold">{shippingText(s)}</p>
              <p className={`mt-0.5 font-semibold ${s.fast ? 'text-dawn' : 'text-ink-2'}`}>{s.arrival}</p>
              <p className="mt-0.5 text-[12px] text-ink-3">제주 · 도서산간 지역은 3,000원이 더 붙어요</p>
            </InfoRow>
            <InfoRow icon="i">
              <p>{p.volume} · {STORAGE[p.storage].label} 보관</p>
              {p.maxEa < DEFAULT_MAX_EA && <p className="mt-0.5 text-[12px] text-ink-3">1회 최대 {p.maxEa}개까지 구매할 수 있어요</p>}
            </InfoRow>
          </div>

          <HanBuyPanel product={p} />
        </section>
      </div>

      {others.length > 0 && (
        <section aria-labelledby="hb-others" className="mt-14">
          <h2 id="hb-others" className="text-[18px] font-extrabold">이 상품, 다른 판매자도 팔아요</h2>
          <p className="mt-1 text-[13px] text-ink-3">가격과 배송비가 판매자마다 달라요.</p>
          <div className="mt-4 overflow-x-auto">
            <table className="w-full min-w-[560px] border-t-2 border-ink text-[14px]">
              <thead>
                <tr className="border-b border-line text-left text-[12px] text-ink-3">
                  <th scope="col" className="py-2.5 font-medium">판매자</th>
                  <th scope="col" className="py-2.5 font-medium">판매가</th>
                  <th scope="col" className="py-2.5 font-medium">배송비</th>
                  <th scope="col" className="py-2.5 font-medium">도착</th>
                  <th scope="col" className="py-2.5"><span className="sr-only">이동</span></th>
                </tr>
              </thead>
              <tbody>
                {others.map((o) => (
                  <tr key={o.no} className="border-b border-line-soft">
                    <td className="py-3 font-semibold">{o.seller.name}</td>
                    <td className="num py-3 font-bold">{o.discountRate > 0 && <span className="mr-1 text-sale">{o.discountRate}%</span>}{num(o.salesPrice)}원</td>
                    <td className="py-3 text-ink-2">{shippingText(o.seller)}</td>
                    <td className={`py-3 ${o.seller.fast ? 'font-semibold text-dawn' : 'text-ink-2'}`}>{o.seller.arrival}</td>
                    <td className="py-3 text-right">
                      <Link href={`/goods/${o.no}`} className="rounded-full border border-line px-3 py-1 text-[12px] hover:border-ink">상품 보기</Link>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </section>
      )}

      <section aria-labelledby="hb-info" className="mt-14">
        <h2 id="hb-info" className="border-b-2 border-ink pb-3 text-[18px] font-extrabold">상품정보</h2>
        <div className="mx-auto max-w-[560px] py-10 text-center">
          <div className="mx-auto max-w-[300px]"><PackShot product={p} /></div>
          <p className="mt-6 text-[15px] leading-[1.9] text-ink-2">
            {p.name} · {p.volume}. 판매자 {s.name}이(가) 직접 보내요. 받으신 뒤에는 {STORAGE[p.storage].label} 보관해 주세요.
          </p>
        </div>
      </section>
    </div>
  );
}
