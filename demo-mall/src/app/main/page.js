import Link from 'next/link';
import HeroBanner from '@/components/HeroBanner';
import ProductRail from '@/components/ProductRail';
import PackShot from '@/components/PackShot';
import { KEYWORDS, PRODUCTS, getProduct } from '@/data/products';
import HanMain from '@/malls/hanbaguni/HanMain';
import { IS_HANBAGUNI, MALL } from '@/mall/config';

export const metadata = { title: { absolute: `${MALL.name} - ${MALL.tagline}` } };

const PICKS = ['5100103', '5100201', '5100301', '5100402', '5100602', '5100701', '5100801', '5100506'].map(getProduct);

function Section({ title, sub, children }) {
  return (
    <section className="wrap mt-16 sm:mt-[72px]">
      <div className="mb-7 text-center">
        <h2 className="text-[24px] font-semibold tracking-[-0.03em] sm:text-[28px]">{title}</h2>
        {sub && <p className="mt-2 text-[15px] text-ink-3">{sub}</p>}
      </div>
      {children}
    </section>
  );
}

export default function MainPage() {
  if (IS_HANBAGUNI) return <HanMain />;
  const onSale = PRODUCTS.filter((p) => p.discountRate >= 10 && !p.isSoldOut).sort((a, b) => b.discountRate - a.discountRate);
  const best = PRODUCTS.filter((p) => !p.isSoldOut).sort((a, b) => b.sales - a.sales).slice(0, 12);

  return (
    <>
      <HeroBanner />

      <Section title="이 상품 어때요?">
        <ProductRail products={PICKS} label="추천 상품" />
      </Section>

      <Section title="카페 재료 바로 찾기" sub="자주 찾는 재료를 눌러 가격을 비교해 보세요">
        <ul className="grid grid-cols-5 gap-x-3 gap-y-6 sm:gap-x-6">
          {KEYWORDS.map((k) => {
            const sample = PRODUCTS.find((p) => p.keyword === k.keyword);
            return (
              <li key={k.keyword}>
                <Link href={`/search?sword=${encodeURIComponent(k.keyword)}&page=1`} className="group block text-center">
                  <div className="mx-auto aspect-square w-full max-w-[120px] overflow-hidden rounded-full bg-wash">
                    <div className="-mt-[8%] transition-transform duration-300 group-hover:-translate-y-1">
                      <PackShot product={sample} />
                    </div>
                  </div>
                  <span className="mt-2.5 block text-[13px] font-medium group-hover:text-brand sm:text-[15px]">{k.keyword}</span>
                </Link>
              </li>
            );
          })}
        </ul>
      </Section>

      <Section title="놓치면 후회할 가격" sub="10% 이상 할인하는 재료만 모았어요">
        <ProductRail products={onSale} label="할인 상품" />
      </Section>

      <section className="wrap mt-16 sm:mt-[72px]">
        <div className="flex flex-col items-start justify-between gap-4 rounded-[6px] bg-dawn px-8 py-7 text-white sm:flex-row sm:items-center">
          <div>
            <p className="font-display text-[22px] tracking-[-0.02em]">새벽배송은 밤 11시까지 주문하세요</p>
            <p className="mt-1 text-[14px] text-white/75">택배배송 · 판매자배송 상품은 도착일이 달라요. 상품 페이지에서 확인할 수 있어요.</p>
          </div>
          <Link href="/search?sword=&page=1" className="shrink-0 rounded-full border border-white/50 px-5 py-2.5 text-[14px] font-medium hover:bg-white/10">
            전체 상품 보기
          </Link>
        </div>
      </section>

      <Section title="지금 가장 많이 담는 재료">
        <ProductRail products={best} label="많이 담는 상품" />
      </Section>
    </>
  );
}
