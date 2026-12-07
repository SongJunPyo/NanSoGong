import { notFound } from 'next/navigation';
import PackShot from '@/components/PackShot';
import Price from '@/components/Price';
import BuyBox from '@/components/BuyBox';
import PickShareBar from '@/components/PickShareBar';
import GoodsFacts from '@/components/GoodsFacts';
import { DELIVERY, DELIVERY_FEE, FREE_DELIVERY_MIN, PRODUCTS, STORAGE, getProduct } from '@/data/products';
import { num, maskName } from '@/lib/format';
import HanGoods from '@/malls/hanbaguni/HanGoods';
import { IS_HANBAGUNI } from '@/mall/config';

export function generateStaticParams() {
  return PRODUCTS.map((p) => ({ productCode: p.no }));
}

export async function generateMetadata({ params }) {
  const { productCode } = await params;
  const p = getProduct(productCode);
  return { title: p ? p.name : '상품을 찾을 수 없어요' };
}

const REVIEWERS = ['김민지', '이서준', '박하은', '최도윤', '정유나', '한지호'];
const REVIEW_LINES = [
  '매장에서 매일 쓰는데 맛이 일정해서 좋아요. 다음에도 이걸로 주문할게요.',
  '새벽에 받아서 바로 오픈 준비에 썼어요. 포장도 꼼꼼했어요.',
  '가격 대비 만족합니다. 대용량이라 카페에서 쓰기 편해요.',
  '라떼에 넣었을 때 손님 반응이 좋았어요.',
];

function Row({ label, children }) {
  return (
    <div className="flex border-b border-line-soft py-[17px] text-[14px]">
      <dt className="w-[128px] shrink-0 text-ink-2">{label}</dt>
      <dd className="min-w-0 flex-1">{children}</dd>
    </div>
  );
}

export default async function GoodsPage({ params }) {
  const { productCode } = await params;
  const p = getProduct(productCode);
  if (!p) notFound();
  if (IS_HANBAGUNI) return <><HanGoods product={p} /><GoodsFacts product={p} /><PickShareBar product={p} /></>;
  const delivery = DELIVERY[p.delivery];
  const reviews = REVIEW_LINES.map((text, i) => ({ text, name: REVIEWERS[(Number(p.no) + i) % REVIEWERS.length] }));

  return (
    <div className="wrap pt-6 sm:pt-[30px]">
      <div className="flex flex-col gap-8 md:flex-row md:gap-[60px]">
        <div className="md:w-[430px] md:shrink-0">
          <div className="overflow-hidden rounded-[4px]">
            <PackShot product={p} soldOut={p.isSoldOut} />
          </div>
        </div>

        <section className="min-w-0 flex-1" aria-labelledby="product-name">
          <p className={`text-[15px] ${p.delivery === 'DAWN' ? 'text-dawn' : 'text-ink-3'}`}>{delivery.label}</p>
          <h1 id="product-name" className="mt-1.5 text-[24px] font-medium leading-[1.4] tracking-[-0.02em]">{p.name}</h1>
          {p.shortDescription && <p className="mt-1.5 text-[14px] text-ink-3">{p.shortDescription}</p>}

          <div className="mt-5"><Price product={p} size="detail" /></div>
          <p className="mt-2 text-[13px] text-ink-2">{p.unitPriceText}</p>
          {p.isLowStock && !p.isSoldOut && <p className="mt-2 text-[13px] font-medium text-sale">품절 임박! 남은 수량이 얼마 없어요</p>}

          <dl className="mt-6 border-t border-line-soft">
            <Row label="배송">
              <p>{delivery.label}</p>
              <p className="mt-1 text-[12px] text-ink-3">{delivery.guide}</p>
            </Row>
            <Row label="배송비">
              {num(DELIVERY_FEE)}원 <span className="text-ink-3">({num(FREE_DELIVERY_MIN / 10000)}만원 이상 무료)</span>
            </Row>
            <Row label="판매자">{p.delivery === 'SELLER' ? p.brand : '새벽곳간'}</Row>
            <Row label="포장타입">{STORAGE[p.storage].pack}</Row>
            <Row label="판매단위">{p.salesUnit}</Row>
            <Row label="중량/용량">{p.volume}</Row>
            <Row label="소비기한">수령일 포함 최소 5일 이상 남은 제품을 보내드려요</Row>
          </dl>

          <BuyBox product={p} />
        </section>
      </div>

      <nav aria-label="상품 정보" className="sticky top-14 z-20 mt-16 grid grid-cols-4 border-y border-line-soft bg-[#fafafa] text-center text-[15px] font-medium">
        <a href="#description" className="border-r border-line-soft py-4 hover:text-brand">상품설명</a>
        <a href="#detail" className="border-r border-line-soft py-4 hover:text-brand">상세정보</a>
        <a href="#review" className="border-r border-line-soft py-4 hover:text-brand">후기 <span className="text-[13px] font-normal text-ink-3">({num(p.reviewCount)})</span></a>
        <a href="#inquiry" className="py-4 hover:text-brand">문의</a>
      </nav>

      <div className="mx-auto max-w-[760px]">
        <section id="description" className="scroll-mt-32 py-16 text-center">
          <p className="text-[14px] text-ink-3">{p.brand}</p>
          <h2 className="mt-2 font-display text-[30px] leading-snug tracking-[-0.03em]">{p.shortDescription || p.name}</h2>
          <div className="mx-auto mt-10 max-w-[360px]"><PackShot product={p} /></div>
          <p className="mx-auto mt-10 max-w-[560px] text-[16px] leading-[1.9] text-ink-2">
            {p.name}은(는) {p.category} 카테고리의 {p.volume} 상품이에요. 받으신 뒤에는 {STORAGE[p.storage].label} 보관해 주세요.
            단가는 {p.unitPriceText}이에요.
          </p>
        </section>

        <section id="detail" className="scroll-mt-32 py-10">
          <h2 className="text-[18px] font-medium">상품고시정보</h2>
          <dl className="mt-4 grid grid-cols-1 border-t border-ink/80 text-[13px] sm:grid-cols-2">
            {[
              ['제품명', p.name],
              ['식품의 유형', p.category],
              ['생산자 및 소재지', `${p.brand} / 상품설명 및 상품이미지 참조`],
              ['포장단위별 내용물의 용량', p.volume],
              ['보관방법', STORAGE[p.storage].label],
              ['소비자상담 관련 전화번호', '새벽곳간 고객센터 0000-0000'],
            ].map(([k, v]) => (
              <div key={k} className="flex border-b border-line-soft">
                <dt className="w-[42%] shrink-0 bg-wash px-4 py-3 text-ink-2">{k}</dt>
                <dd className="px-4 py-3">{v}</dd>
              </div>
            ))}
          </dl>
        </section>

        <section id="review" className="scroll-mt-32 py-10">
          <h2 className="text-[18px] font-medium">상품 후기 <span className="text-ink-3">{num(p.reviewCount)}</span></h2>
          <ul className="mt-4 border-t border-ink/80">
            {reviews.map((r) => (
              <li key={r.name + r.text} className="flex gap-6 border-b border-line-soft py-6 text-[14px]">
                <span className="w-[90px] shrink-0 font-medium">{maskName(r.name)}</span>
                <p className="leading-relaxed text-ink-2">{r.text}</p>
              </li>
            ))}
          </ul>
        </section>

        <section id="inquiry" className="scroll-mt-32 py-10">
          <h2 className="text-[18px] font-medium">상품 문의</h2>
          <p className="mt-4 border-y border-line-soft py-16 text-center text-[14px] text-ink-3">아직 등록된 문의가 없어요.</p>
        </section>
      </div>
      <GoodsFacts product={p} />
      <PickShareBar product={p} />
    </div>
  );
}
