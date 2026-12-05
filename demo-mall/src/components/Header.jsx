'use client';

import Link from 'next/link';
import { useRouter, useSearchParams, usePathname } from 'next/navigation';
import { useEffect, useState } from 'react';
import Logo from './Logo';
import PackShot from './PackShot';
import { IconCart, IconHeart, IconMenu, IconMoon, IconPin, IconSearch } from './Icons';
import { useMall, useCartItems } from '@/lib/store';
import { useHydrated } from '@/lib/useHydrated';
import { CATEGORIES, getDeal } from '@/data/products';

function SearchBox({ className = '' }) {
  const router = useRouter();
  const params = useSearchParams();
  const pathname = usePathname();
  const current = pathname === '/search' ? params.get('sword') ?? '' : '';

  return (
    <form
      role="search"
      className={`relative ${className}`}
      onSubmit={(e) => {
        e.preventDefault();
        const word = String(new FormData(e.currentTarget).get('sword') ?? '').trim();
        if (!word) return;
        router.push(`/search?sword=${encodeURIComponent(word)}&page=1`);
      }}
    >
      <label htmlFor={`gnb-search${className.includes('sm:hidden') ? '-m' : ''}`} className="sr-only">검색어</label>
      <input
        key={current}
        id={`gnb-search${className.includes('sm:hidden') ? '-m' : ''}`}
        name="sword"
        type="search"
        defaultValue={current}
        placeholder="검색어를 입력해주세요"
        className="h-12 w-full rounded-md border border-brand bg-white pl-4 pr-12 text-[15px] outline-none placeholder:text-ink-3"
      />
      <button type="submit" aria-label="검색" className="absolute right-2 top-1/2 -translate-y-1/2 p-1.5 text-brand">
        <IconSearch />
      </button>
    </form>
  );
}

export function CartAddedPopover() {
  const lastAdded = useMall((s) => s.lastAdded);
  const [visibleAt, setVisibleAt] = useState(null);

  useEffect(() => {
    if (!lastAdded) return undefined;
    setVisibleAt(lastAdded.at);
    const t = setTimeout(() => setVisibleAt(null), 2800);
    return () => clearTimeout(t);
  }, [lastAdded]);

  if (!lastAdded || visibleAt !== lastAdded.at) return null;
  const found = getDeal(lastAdded.dealNo);
  if (!found) return null;
  return (
    <div
      role="status"
      className="absolute right-0 top-[calc(100%+12px)] z-40 flex w-[320px] items-center gap-3 border border-line bg-white p-4 shadow-[0_6px_18px_rgba(0,0,0,.08)] motion-safe:animate-[pop_.22s_ease-out]"
    >
      <div className="w-[46px] shrink-0"><PackShot product={found.product} /></div>
      <div className="min-w-0">
        <p className="truncate text-[13px] text-ink-2">{found.product.name}</p>
        <p className="mt-0.5 text-[14px] font-semibold">
          장바구니에 상품을 담았습니다.
          {lastAdded.merged && <span className="block text-[12px] font-normal text-ink-2">이미 담은 상품의 수량을 추가했습니다.</span>}
        </p>
      </div>
      <style>{'@keyframes pop{from{opacity:0;transform:translateY(-6px)}to{opacity:1;transform:none}}'}</style>
    </div>
  );
}

export default function Header() {
  const hydrated = useHydrated();
  const router = useRouter();
  const session = useMall((s) => s.session);
  const member = useMall((s) => (s.session ? s.members[s.session] : null));
  const logout = useMall((s) => s.logout);
  const items = useCartItems();
  const count = hydrated ? items.length : 0;
  const loggedIn = hydrated && Boolean(session);
  const [catOpen, setCatOpen] = useState(false);

  return (
    <header className="bg-white">
      <p className="bg-dawn px-4 py-2 text-center text-[12.5px] text-white/90">
        난소공 시연용 가상 쇼핑몰이에요. 실제 주문·결제·배송은 일어나지 않아요.
      </p>

      <div className="wrap">
        <div className="flex h-10 items-center justify-end gap-3 text-[12px] text-ink">
          {loggedIn ? (
            <>
              <Link href="/mypage/order" className="font-medium text-brand">{member?.name}님</Link>
              <span className="h-3 w-px bg-line" />
              <button
                type="button"
                onClick={() => {
                  logout();
                  router.push('/main');
                }}
              >
                로그아웃
              </button>
            </>
          ) : (
            <>
              <Link href="/member/signup" className="font-medium text-brand">회원가입</Link>
              <span className="h-3 w-px bg-line" />
              <Link href="/member/login">로그인</Link>
            </>
          )}
          <span className="h-3 w-px bg-line" />
          <span className="text-ink-2">고객센터</span>
        </div>

        <div className="flex items-center gap-4 pb-5 pt-1 sm:gap-8">
          <Link href="/main" aria-label="새벽곳간 홈" className="shrink-0">
            <Logo />
          </Link>
          <SearchBox className="hidden flex-1 sm:block sm:max-w-[400px]" />
          <nav aria-label="내 메뉴" className="ml-auto flex items-center gap-4 text-ink sm:gap-5">
            <Link href={loggedIn ? '/mypage/address' : '/member/login?internalUrl=%2Fmypage%2Faddress'} aria-label="배송지 관리" className="hidden sm:block hover:text-brand">
              <IconPin />
            </Link>
            <span aria-hidden="true" className="hidden text-ink-3 sm:block"><IconHeart /></span>
            <div className="relative">
              <Link href="/cart" aria-label={`장바구니, 상품 ${count}개`} className="relative block hover:text-brand">
                <IconCart />
                {count > 0 && (
                  <span className="absolute -right-2 -top-1 flex h-[18px] min-w-[18px] items-center justify-center rounded-full bg-brand px-1 text-[10px] font-semibold text-white">
                    {count}
                  </span>
                )}
              </Link>
              {hydrated && <CartAddedPopover />}
            </div>
          </nav>
        </div>
        <SearchBox className="pb-4 sm:hidden" />
      </div>

      <div className="sticky top-0 z-30 border-b border-line-soft bg-white shadow-[0_3px_4px_rgba(0,0,0,.04)]">
        <div className="wrap relative flex h-14 items-center">
          <div
            className="relative h-full"
            onMouseEnter={() => setCatOpen(true)}
            onMouseLeave={() => setCatOpen(false)}
          >
            <button
              type="button"
              aria-expanded={catOpen}
              aria-controls="category-menu"
              onClick={() => setCatOpen((v) => !v)}
              className="flex h-full items-center gap-3 pr-6 text-[16px] font-semibold hover:text-brand"
            >
              <IconMenu />
              카테고리
            </button>
            {catOpen && (
              <ul id="category-menu" className="absolute left-0 top-full z-40 w-[250px] border border-line bg-white py-2">
                {CATEGORIES.map((c) => (
                  <li key={c}>
                    <Link
                      href={`/search?sword=&category=${encodeURIComponent(c)}`}
                      onClick={() => setCatOpen(false)}
                      className="block px-5 py-2.5 text-[14px] hover:bg-wash hover:font-medium hover:text-brand"
                    >
                      {c}
                    </Link>
                  </li>
                ))}
              </ul>
            )}
          </div>
          <nav aria-label="주요 메뉴" className="flex flex-1 items-center justify-start gap-1 overflow-x-auto text-[16px] font-semibold sm:justify-center">
            <Link href="/search?sword=&sorted_type=new" className="shrink-0 px-3 py-2 hover:text-brand sm:px-6">신상품</Link>
            <Link href="/search?sword=&sorted_type=sales" className="shrink-0 px-3 py-2 hover:text-brand sm:px-6">베스트</Link>
            <Link href="/search?sword=&sorted_type=price_asc" className="shrink-0 px-3 py-2 hover:text-brand sm:px-6">알뜰쇼핑</Link>
            <Link href="/search?sword=&sorted_type=benefit" className="shrink-0 px-3 py-2 hover:text-brand sm:px-6">특가/혜택</Link>
          </nav>
          <span className="hidden shrink-0 items-center gap-1.5 rounded-full border border-dawn/30 px-4 py-1.5 text-[13px] text-dawn lg:flex">
            <IconMoon />
            <b className="font-semibold">새벽배송</b> 안내
          </span>
        </div>
      </div>
    </header>
  );
}
