'use client';

import Link from 'next/link';
import { usePathname, useRouter, useSearchParams } from 'next/navigation';
import HanLogo from './HanLogo';
import { IconCart, IconMenu, IconSearch } from '@/components/Icons';
import { CartAddedPopover } from '@/components/Header';
import { useMall, useCartItems } from '@/lib/store';
import { useHydrated } from '@/lib/useHydrated';
import { KEYWORDS } from '@/data/products';

function IconUser(props) {
  return (
    <svg viewBox="0 0 24 24" width="26" height="26" fill="none" stroke="currentColor" strokeWidth="1.6" aria-hidden="true" {...props}>
      <circle cx="12" cy="8.5" r="3.8" />
      <path d="M4.5 20.5c1.2-3.8 4-5.6 7.5-5.6s6.3 1.8 7.5 5.6" strokeLinecap="round" />
    </svg>
  );
}

function IconTruck(props) {
  return (
    <svg viewBox="0 0 24 24" width="26" height="26" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinejoin="round" aria-hidden="true" {...props}>
      <path d="M2.5 6.5h11v9h-11zM13.5 9.5h4l3 3v3h-7z" />
      <circle cx="6.5" cy="17.5" r="1.7" fill="#fff" />
      <circle cx="17" cy="17.5" r="1.7" fill="#fff" />
    </svg>
  );
}

function SearchBox() {
  const router = useRouter();
  const params = useSearchParams();
  const pathname = usePathname();
  const current = pathname === '/search' ? params.get('sword') ?? '' : '';
  return (
    <form
      role="search"
      className="relative min-w-0 flex-1 sm:max-w-[460px]"
      onSubmit={(e) => {
        e.preventDefault();
        const word = String(new FormData(e.currentTarget).get('sword') ?? '').trim();
        if (word) router.push(`/search?sword=${encodeURIComponent(word)}&page=1`);
      }}
    >
      <label htmlFor="hb-search" className="sr-only">검색어</label>
      <input
        key={current}
        id="hb-search"
        name="sword"
        type="search"
        defaultValue={current}
        placeholder="카페 재료를 검색해 보세요"
        className="h-11 w-full rounded-full bg-[#f1f2f4] pl-5 pr-14 text-[15px] outline-none placeholder:text-[#9a9a9a] focus:bg-white focus:ring-2 focus:ring-brand/40"
      />
      <button type="submit" aria-label="검색" className="absolute right-1.5 top-1/2 flex h-8 w-8 -translate-y-1/2 items-center justify-center rounded-full bg-brand text-white">
        <IconSearch width="18" height="18" strokeWidth="2.4" />
      </button>
    </form>
  );
}

export default function HanHeader() {
  const hydrated = useHydrated();
  const router = useRouter();
  const session = useMall((s) => s.session);
  const member = useMall((s) => (s.session ? s.members[s.session] : null));
  const logout = useMall((s) => s.logout);
  const items = useCartItems();
  const loggedIn = hydrated && Boolean(session);
  const count = hydrated ? items.length : 0;

  return (
    <header className="bg-white">
      <p className="bg-[#2b2b2b] px-4 py-1.5 text-center text-[12px] text-white/85">
        난소공 시연용 가상 오픈마켓이에요. 판매자 · 상품 · 가격은 모두 가상이며 실제 결제는 일어나지 않아요.
      </p>
      <div className="border-b border-line-soft">
        <div className="wrap flex h-10 items-center justify-between text-[13px]">
          <nav aria-label="기획 메뉴" className="flex items-center gap-4 overflow-x-auto font-semibold text-ink">
            <Link href="/search?sword=&sorted_type=review" className="shrink-0 hover:text-brand">베스트</Link>
            <Link href="/search?sword=&benefit=fast" className="shrink-0 hover:text-brand">내일도착</Link>
            <Link href="/search?sword=&benefit=free" className="shrink-0 hover:text-brand">무료배송</Link>
            <Link href="/search?sword=&seller=HB01" className="hidden shrink-0 hover:text-brand sm:inline">한바구니직영</Link>
          </nav>
          <div className="flex shrink-0 items-center gap-3 text-[12px] text-ink-2">
            {loggedIn ? (
              <>
                <Link href="/mypage/order" className="font-semibold text-ink">{member?.name}님</Link>
                <button type="button" onClick={() => { logout(); router.push('/main'); }}>로그아웃</button>
              </>
            ) : (
              <>
                <Link href="/member/login">로그인</Link>
                <Link href="/member/signup">회원가입</Link>
              </>
            )}
            <span className="hidden sm:inline">고객센터</span>
          </div>
        </div>
      </div>

      <div className="sticky top-0 z-30 bg-white shadow-[0_2px_10px_-2px_rgba(0,0,0,.08),0_0_1px_rgba(0,0,0,.2)]">
        <div className="wrap flex h-[72px] items-center gap-3 sm:gap-6">
          <button type="button" aria-label="전체 카테고리" className="hidden text-ink sm:block" onClick={() => router.push('/search?sword=')}>
            <IconMenu width="24" height="24" />
          </button>
          <Link href="/main" aria-label="한바구니 홈" className="shrink-0"><HanLogo /></Link>
          <SearchBox />
          <nav aria-label="내 메뉴" className="ml-auto flex items-center gap-4 text-ink sm:gap-6">
            <Link href={loggedIn ? '/mypage/address' : '/member/login?internalUrl=%2Fmypage%2Faddress'} aria-label="내 정보" className="hidden hover:text-brand sm:block"><IconUser /></Link>
            <Link href={loggedIn ? '/mypage/order' : '/member/login?internalUrl=%2Fmypage%2Forder'} aria-label="주문 · 배송 조회" className="hidden hover:text-brand sm:block"><IconTruck /></Link>
            <div className="relative">
              <Link href="/cart" aria-label={`장바구니, 상품 ${count}개`} className="relative block hover:text-brand">
                <IconCart width="26" height="26" />
                {count > 0 && (
                  <span className="num absolute -right-2 -top-1.5 flex h-[18px] min-w-[18px] items-center justify-center rounded-full bg-brand px-1 text-[10px] font-bold text-white">{count}</span>
                )}
              </Link>
              {hydrated && <CartAddedPopover />}
            </div>
          </nav>
        </div>
        <div className="wrap hidden h-11 items-center gap-2 overflow-x-auto sm:flex" aria-label="연관 검색어">
          {KEYWORDS.map((k) => (
            <Link
              key={k.keyword}
              href={`/search?sword=${encodeURIComponent(k.keyword)}&page=1`}
              className="shrink-0 rounded-full border border-line px-3 py-1 text-[13px] text-ink-2 hover:border-brand hover:text-brand"
            >
              {k.keyword}
            </Link>
          ))}
        </div>
      </div>
    </header>
  );
}
