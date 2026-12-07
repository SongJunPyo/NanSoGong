import Link from 'next/link';
import { ListingCard, ListingRow } from './Listing';
import { CATEGORIES, SELLERS, SORTS, searchProducts } from '@/data/products';
import { num } from '@/lib/format';
import PickStart from '@/components/PickStart';
import { PICK_LIMIT } from '@/lib/pick';
import { pickReturnUrl } from '@/lib/pickReturn';

const PAGE_SIZE = 20;

function href(base, patch) {
  const next = { ...base, ...patch };
  const qs = new URLSearchParams();
  Object.entries(next).forEach(([k, v]) => {
    if (v !== undefined && v !== null && (v !== '' || k === 'sword')) qs.set(k, String(v));
  });
  return `/search?${qs.toString()}`;
}

function Filter({ title, param, current, options, base }) {
  return (
    <div className="border-b border-line-soft py-4">
      <h3 className="text-[14px] font-bold">{title}</h3>
      <ul className="mt-2.5 space-y-2">
        {options.map(([value, label]) => {
          const on = current === value;
          return (
            <li key={value}>
              <Link
                href={href(base, { [param]: on ? '' : value, page: 1 })}
                aria-current={on ? 'true' : undefined}
                className={`flex items-center gap-2 text-[13px] ${on ? 'font-semibold text-brand' : 'text-ink-2 hover:text-ink'}`}
              >
                <span aria-hidden="true" className={`flex h-4 w-4 items-center justify-center rounded-full border ${on ? 'border-brand bg-brand text-white' : 'border-[#c8c8c8]'}`}>
                  {on && <svg viewBox="0 0 12 12" width="9" height="9"><path d="M2.5 6.2l2.2 2.2 4.8-4.8" fill="none" stroke="currentColor" strokeWidth="1.8" /></svg>}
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

export default function HanSearch({ sp }) {
  const sword = (sp.sword ?? '').trim();
  const sort = SORTS.some((s) => s.value === sp.sorted_type) ? sp.sorted_type : 'recommend';
  const benefit = sp.benefit ?? '';
  const seller = sp.seller ?? '';
  const category = sp.category ?? '';
  const page = Math.max(1, Number(sp.page) || 1);
  const base = { sword, sorted_type: sort === 'recommend' ? '' : sort, benefit, seller, category, page };

  const pickReturn = pickReturnUrl(sp); // 난소공 "쇼핑몰에서 찾아보기"면 광고 없이 상위 10개만, 페이지 없이
  const all = searchProducts({ keyword: sword, sort, benefit, seller, category });
  const ads = sword && !pickReturn ? all.filter((p) => p.isAd && !p.isSoldOut).slice(0, 4) : [];
  const pages = pickReturn ? 1 : Math.max(1, Math.ceil(all.length / PAGE_SIZE));
  const list = pickReturn ? all.slice(0, PICK_LIMIT) : all.slice((page - 1) * PAGE_SIZE, page * PAGE_SIZE);
  const sellerName = SELLERS.find((s) => s.id === seller)?.name;

  return (
    <div className="wrap">
      <div className="flex flex-wrap items-end gap-x-3 gap-y-1 pb-5 pt-8">
        <h1 className="text-[24px] font-extrabold tracking-[-0.02em]">
          {sword ? <><span className="text-brand">{sword}</span> 검색결과</> : sellerName ?? '전체 상품'}
        </h1>
        <p className="num pb-1 text-[14px] text-ink-3">{num(all.length)}개</p>
      </div>

      {pickReturn && <PickStart returnUrl={pickReturn} />}

      <div className="flex gap-8">
        <aside aria-label="필터" className="hidden w-[190px] shrink-0 md:block">
          <div className="flex items-center justify-between border-b-2 border-ink pb-3">
            <span className="text-[15px] font-extrabold">필터</span>
            {(benefit || seller || category) && (
              <Link href={href(base, { benefit: '', seller: '', category: '', page: 1 })} className="text-[12px] text-ink-3 hover:text-ink">초기화</Link>
            )}
          </div>
          <Filter title="배송혜택" param="benefit" current={benefit} base={base} options={[['free', '무료배송'], ['fast', '내일도착 보장']]} />
          <Filter title="판매처" param="seller" current={seller} base={base} options={SELLERS.map((s) => [s.id, s.name])} />
          <Filter title="카테고리" param="category" current={category} base={base} options={CATEGORIES.map((c) => [c, c])} />
        </aside>

        <section aria-label="검색 결과" className="min-w-0 flex-1">
          <ul aria-label="정렬" className="flex flex-wrap gap-1.5 border-b border-line pb-3">
            {SORTS.map((s) => (
              <li key={s.value}>
                <Link
                  href={href(base, { sorted_type: s.value === 'recommend' ? '' : s.value, page: 1 })}
                  aria-current={sort === s.value ? 'true' : undefined}
                  className={`inline-block rounded-full px-3.5 py-1.5 text-[13px] ${sort === s.value ? 'bg-ink font-bold text-white' : 'bg-wash text-ink-2 hover:text-ink'}`}
                >
                  {s.label}
                </Link>
              </li>
            ))}
          </ul>

          {ads.length > 0 && page === 1 && (
            <section aria-label="추천상품 광고" className="mt-5 rounded-[8px] bg-wash p-4">
              <h2 className="flex items-center gap-1.5 text-[15px] font-bold">추천상품 <span className="text-[11px] font-normal text-ink-3">광고</span></h2>
              <ul className="mt-3 grid grid-cols-2 gap-3 lg:grid-cols-4">
                {ads.map((p) => <li key={p.no}><ListingCard product={p} compact /></li>)}
              </ul>
            </section>
          )}

          {list.length === 0 ? (
            <div className="py-28 text-center">
              <p className="text-[16px] font-bold">검색 결과가 없어요</p>
              <p className="mt-2 text-[14px] text-ink-3">필터를 풀거나 &apos;우유&apos; · &apos;원두&apos;처럼 짧은 단어로 검색해 보세요.</p>
            </div>
          ) : (
            <>
              <h2 className="mt-7 text-[17px] font-extrabold">한눈에 보는 상품</h2>
              <ul>{list.map((p) => <li key={p.no}><ListingRow product={p} /></li>)}</ul>
            </>
          )}

          {pages > 1 && (
            <nav aria-label="페이지" className="mt-10 flex justify-center gap-1">
              {Array.from({ length: pages }, (_, i) => i + 1).map((n) => (
                <Link
                  key={n}
                  href={href(base, { page: n })}
                  aria-current={n === page ? 'page' : undefined}
                  className={`num flex h-9 min-w-9 items-center justify-center rounded-full text-[13px] ${n === page ? 'bg-brand font-bold text-white' : 'text-ink-2 hover:bg-wash'}`}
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
