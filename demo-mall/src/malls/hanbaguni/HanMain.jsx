import Link from 'next/link';
import PackShot from '@/components/PackShot';
import Countdown from './Countdown';
import { ListingCard, Stars } from './Listing';
import { KEYWORDS, PRODUCTS, shippingText } from '@/data/products';
import { num } from '@/lib/format';

function Title({ children, more }) {
  return (
    <div className="mb-4 flex items-end justify-between">
      <h2 className="text-[22px] font-extrabold tracking-[-0.02em]">{children}</h2>
      {more && <Link href={more} className="text-[13px] text-ink-3 hover:text-ink">더보기 &gt;</Link>}
    </div>
  );
}

function Banner({ bg, ink, title, body, href, products }) {
  return (
    <Link href={href} className="group relative flex h-[230px] overflow-hidden rounded-[12px] p-7 sm:h-[260px]" style={{ background: bg, color: ink }}>
      <div className="relative z-10 max-w-[60%]">
        <p className="whitespace-pre-line font-display text-[30px] leading-[1.15] sm:text-[36px]">{title}</p>
        <p className="mt-3 text-[14px] opacity-85">{body}</p>
      </div>
      <div className="absolute -bottom-4 right-3 flex items-end" aria-hidden="true">
        {products.map((p, i) => (
          <div key={p.no} className={`w-[92px] transition-transform duration-300 group-hover:-translate-y-1 sm:w-[118px] ${i === 1 ? '-ml-6 mb-4' : '-ml-6'}`}>
            <PackShot product={p} bare />
          </div>
        ))}
      </div>
    </Link>
  );
}

export default function HanMain() {
  const live = PRODUCTS.filter((p) => !p.isSoldOut);
  const pick = (nos) => nos.map((no) => PRODUCTS.find((p) => p.no === no)).filter(Boolean);
  const deal = [...live].sort((a, b) => b.discountRate - a.discountRate || b.sales - a.sales)[0];
  const best = [...live].sort((a, b) => b.sales - a.sales).slice(0, 8);
  const free = live.filter((p) => p.seller.fee === 0 || p.seller.freeMin === 0).sort((a, b) => b.reviewCount - a.reviewCount).slice(0, 4);

  return (
    <div className="wrap pt-6">
      <div className="grid gap-3 md:grid-cols-2">
        <Banner
          bg="#d9480f"
          ink="#fff"
          title={'카페 재료\n최저가 모음'}
          body="판매자별 가격과 배송비를 한 번에 비교하세요"
          href="/search?sword=%EC%9B%90%EB%91%90&page=1"
          products={pick(['6100201', '6100103', '6100501'])}
        />
        <Banner
          bg="#e6f3ef"
          ink="#0b4f42"
          title={'내일 도착 보장\n한바구니직영'}
          body="밤 10시 전 주문하면 내일 받아요"
          href="/search?sword=&seller=HB01"
          products={pick(['6100301', '6100701', '6100801'])}
        />
      </div>

      <nav aria-label="재료 바로가기" className="mt-8">
        <ul className="grid grid-cols-5 gap-y-5 sm:grid-cols-10">
          {KEYWORDS.map((k) => {
            const sample = PRODUCTS.find((p) => p.keyword === k.keyword);
            return (
              <li key={k.keyword}>
                <Link href={`/search?sword=${encodeURIComponent(k.keyword)}&page=1`} className="group flex flex-col items-center gap-2">
                  <span className="block h-[60px] w-[60px] overflow-hidden rounded-full bg-wash ring-1 ring-line-soft group-hover:ring-brand">
                    <span className="block -mt-[6px]"><PackShot product={sample} bare /></span>
                  </span>
                  <span className="text-[13px] font-medium group-hover:text-brand">{k.keyword}</span>
                </Link>
              </li>
            );
          })}
        </ul>
      </nav>

      {deal && (
        <section className="mt-12" aria-labelledby="timedeal">
          <Title more="/search?sword=&sorted_type=price_asc"><span id="timedeal">타임딜</span></Title>
          <Link href={`/goods/${deal.no}`} className="flex flex-col overflow-hidden rounded-[12px] bg-white shadow-[0_2px_10px_-2px_rgba(0,0,0,.06),0_0_1px_rgba(0,0,0,.28)] sm:flex-row">
            <div className="bg-wash sm:w-[46%]"><div className="mx-auto max-w-[300px]"><PackShot product={deal} bare /></div></div>
            <div className="flex flex-1 flex-col justify-center p-7">
              <Countdown />
              <p className="mt-1 text-[12px] text-ink-3">오늘 자정에 끝나요</p>
              <p className="mt-4 text-[13px] text-ink-3">{deal.seller.name}</p>
              <p className="mt-1 text-[18px] font-bold leading-snug">{deal.name}</p>
              <p className="mt-3 flex items-baseline gap-2">
                <span className="num text-[26px] font-extrabold text-sale">{deal.discountRate}%</span>
                <span className="num text-[26px] font-extrabold">{num(deal.salesPrice)}원</span>
                <span className="num text-[14px] text-ink-3 line-through">{num(deal.basePrice)}원</span>
              </p>
              <div className="mt-2"><Stars rating={deal.rating} count={deal.reviewCount} buys={deal.sales} /></div>
              <p className="mt-2 text-[13px] text-ink-2">{shippingText(deal.seller)} · {deal.seller.arrival}</p>
            </div>
          </Link>
        </section>
      )}

      <section className="mt-12">
        <Title more="/search?sword=&sorted_type=review">카페 사장님이 많이 산 상품</Title>
        <ul className="grid grid-cols-2 gap-3 sm:gap-4 lg:grid-cols-4">
          {best.map((p) => <li key={p.no}><ListingCard product={p} /></li>)}
        </ul>
      </section>

      <section className="mt-12">
        <Title more="/search?sword=&benefit=free">배송비 걱정 없는 무료배송</Title>
        <ul className="grid grid-cols-2 gap-3 sm:gap-4 lg:grid-cols-4">
          {free.map((p) => <li key={p.no}><ListingCard product={p} /></li>)}
        </ul>
      </section>
    </div>
  );
}
