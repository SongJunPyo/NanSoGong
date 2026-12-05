'use client';

import Link from 'next/link';
import { usePathname, useRouter } from 'next/navigation';
import { useEffect } from 'react';
import { useMall } from '@/lib/store';
import { useHydrated } from '@/lib/useHydrated';

const MENU = [
  { href: '/mypage/order', label: '주문 내역' },
  { href: '/mypage/address', label: '배송지 관리' },
  { href: '/mypage/payment', label: '결제수단' },
];

export default function MypageShell({ children }) {
  const hydrated = useHydrated();
  const router = useRouter();
  const pathname = usePathname();
  const member = useMall((s) => (s.session ? s.members[s.session] : null));

  useEffect(() => {
    if (hydrated && !member) router.replace(`/member/login?internalUrl=${encodeURIComponent(pathname)}`);
  }, [hydrated, member, router, pathname]);

  if (!hydrated || !member) return <div className="wrap min-h-[50vh]" />;

  return (
    <div className="bg-wash pb-20">
      <div className="wrap pt-10">
        <div className="flex items-center gap-5 rounded-[6px] bg-white px-7 py-6">
          <span className="flex h-14 w-14 items-center justify-center rounded-full bg-brand-tint font-display text-[22px] text-brand">
            {member.name.slice(0, 1)}
          </span>
          <div>
            <p className="text-[20px] font-semibold">{member.name}님</p>
            <p className="mt-0.5 text-[13px] text-ink-3">{member.loginId}</p>
          </div>
        </div>

        <div className="mt-6 flex flex-col gap-6 md:flex-row md:items-start">
          <nav aria-label="마이페이지" className="w-full rounded-[6px] bg-white md:w-[200px] md:shrink-0">
            <h2 className="px-5 pb-2 pt-6 text-[18px] font-semibold">마이페이지</h2>
            <ul className="flex md:block">
              {MENU.map((m) => {
                const active = pathname.startsWith(m.href);
                return (
                  <li key={m.href} className="flex-1">
                    <Link
                      href={m.href}
                      aria-current={active ? 'page' : undefined}
                      className={`flex items-center justify-between px-5 py-3.5 text-[14px] ${active ? 'bg-wash font-semibold text-brand' : 'hover:bg-wash'}`}
                    >
                      {m.label}
                    </Link>
                  </li>
                );
              })}
            </ul>
          </nav>
          <section className="min-w-0 flex-1 rounded-[6px] bg-white px-6 py-7 sm:px-8">{children}</section>
        </div>
      </div>
    </div>
  );
}
