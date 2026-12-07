import Link from 'next/link';
import ProductCard from '@/components/ProductCard';
import { CATEGORIES, DELIVERY, SORTS, searchProducts } from '@/data/products';
import HanSearch from '@/malls/hanbaguni/HanSearch';
import { IS_HANBAGUNI } from '@/mall/config';
import PickStart from '@/components/PickStart';
import { PICK_LIMIT } from '@/lib/pick';
import { pickReturnUrl } from '@/lib/pickReturn';

const PAGE_SIZE = 20;

export async function generateMetadata({ searchParams }) {
  const { sword = '' } = await searchParams;
  return { title: sword ? `'${sword}' 검색결과` : '전체 상품' };
}

function buildHref(base, patch) {
  const next = { ...base, ...patch };
  const qs = new URLSearchParams();
  Object.entries(next).forEach(([k, v]) => {
    if (v !== undefined && v !== null && (v !== '' || k === 'sword')) qs.set(k, String(v));
  });
  return `/search?${qs.toString()}`;
}

function FilterGroup({ title, options, current, param, base }) {
  return (
    <div className="border-b border-line-soft py-5">
      <h3 className="text-[15px] font-medium">{title}</h3>
      <ul className="mt-3 space-y-2.5">
        {options.map(([value, label]) => {
          const active = current === value;
          return (
            <li key={value}>
              <Link
                href={buildHref(base, { [param]: active ? '' : value, page: 1 })}
                aria-current={active ? 'true' : undefined}
                className={`flex items-center gap-2 text-[14px] ${active ? 'font-medium text-brand' : 'text-ink hover:text-brand'}`}
              >
                <span
                  aria-hidden="true"
                  className={`flex h-[18px] w-[18px] items-center justify-center rounded-full border ${active ? 'border-brand bg-brand' : 'border-[#ccc]'}`}
                >
                  {active && <span className="h-1.5 w-1.5 rounded-full bg-white" />}
                </span>
                {label}
              </Link>
            </li>
          );
        })}
      </ul>
    </div>
  );
}

export default async function SearchPage({ searchParams }) {
  const sp = await searchParams;
  if (IS_HANBAGUNI) return <HanSearch sp={sp} />;
  const sword = (sp.sword ?? '').trim();
  const sort = SORTS.some((s) => s.value === sp.sorted_type) ? sp.sorted_type : 'recommend';
  const category = sp.category ?? '';
  const delivery = sp.delivery ?? '';
  const page = Math.max(1, Number(sp.page) || 1);
  const base = { sword, sorted_type: sort === 'recommend' ? '' : sort, category, delivery, page };

  const pickReturn = pickReturnUrl(sp); // 난소공 "쇼핑몰에서 찾아보기"면 상위 10개만, 페이지 없이
  const all = searchProducts({ keyword: sword, sort, category, delivery });
  const pages = pickReturn ? 1 : Math.max(1, Math.ceil(all.length / PAGE_SIZE));
  const list = pickReturn ? all.slice(0, PICK_LIMIT) : all.slice((page - 1) * PAGE_SIZE, page * PAGE_SIZE);
  const heading = sword ? (
    <>
      <span className="text-brand">&apos;{sword}&apos;</span>에 대한 검색결과
    </>
  ) : category ? (
    category
  ) : (
    '전체 상품'
  );

  return (
    <div className="wrap">
      <h1 className="page-title">{heading}</h1>
      {pickReturn && <PickStart returnUrl={pickReturn} />}

      <div className="flex gap-12">
        <aside aria-label="필터" className="hidden w-[220px] shrink-0 md:block">
          <div className="flex items-center justify-between border-b border-line-soft pb-4">
            <span className="text-[15px] font-medium">필터</span>
            {(category || delivery) && (
              <Link href={buildHref(base, { category: '', delivery: '', page: 1 })} className="text-[13px] text-ink-3 hover:text-ink">
                초기화
              </Link>
            )}
          </div>
          <FilterGroup title="카테고리" param="category" current={category} base={base} options={CATEGORIES.map((c) => [c, c])} />
          <FilterGroup
            title="배송"
            param="delivery"
            current={delivery}
            base={base}
            options={Object.entries(DELIVERY).map(([k, v]) => [k, v.label])}
          />
        </aside>

        <section className="min-w-0 flex-1" aria-label="검색 결과">
          <div className="flex flex-wrap items-center justify-between gap-3 pb-5">
            <p className="text-[14px] text-ink-2">총 <b className="font-medium text-ink">{all.length}</b>건</p>
            <ul className="flex flex-wrap items-center gap-x-1 text-[13px]" aria-label="정렬">
              {SORTS.map((s, i) => (
                <li key={s.value} className="flex items-center">
                  {i > 0 && <span aria-hidden="true" className="mx-2 h-2.5 w-px bg-line" />}
                  <Link
                    href={buildHref(base, { sorted_type: s.value === 'recommend' ? '' : s.value, page: 1 })}
                    aria-current={sort === s.value ? 'true' : undefined}
                    className={sort === s.value ? 'font-semibold text-ink' : 'text-ink-3 hover:text-ink'}
                  >
                    {s.label}
                  </Link>
                </li>
              ))}
            </ul>
          </div>

          {list.length === 0 ? (
            <div className="border-t border-line-soft py-28 text-center">
              <p className="text-[16px] font-medium">검색된 상품이 없어요</p>
              <p className="mt-2 text-[14px] text-ink-3">철자를 확인하거나 &apos;우유&apos; · &apos;원두&apos;처럼 짧은 단어로 검색해 보세요.</p>
            </div>
          ) : (
            <ul className="grid grid-cols-2 gap-x-4 gap-y-10 sm:grid-cols-3 sm:gap-x-[18px] sm:gap-y-12">
              {list.map((p) => (
                <li key={p.no}>
                  <ProductCard product={p} />
                </li>
              ))}
            </ul>
          )}

          {pages > 1 && (
            <nav aria-label="페이지" className="mt-14 flex justify-center gap-1">
              {Array.from({ length: pages }, (_, i) => i + 1).map((n) => (
                <Link
                  key={n}
                  href={buildHref(base, { page: n })}
                  aria-current={n === page ? 'page' : undefined}
                  className={`flex h-9 min-w-9 items-center justify-center border text-[13px] ${n === page ? 'border-brand bg-brand-tint font-semibold text-brand' : 'border-line text-ink-2 hover:bg-wash'}`}
                >
                  {n}
                </Link>
              ))}
            </nav>
          )}
        </section>
      </div>
    </div>
  );
}
