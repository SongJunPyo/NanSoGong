import { Link, useLocation } from 'react-router-dom'

const TABS = [
  { label: '메뉴 관리', to: '/menu' },
  { label: '메뉴 분석', to: '/menu/analysis' },
]

/** 메뉴 관리·분석 공통 탭. 기존 추천·추가 결과 주소는 메뉴 관리로 표시한다. */
export default function MenuTabs() {
  const { pathname } = useLocation()
  return (
    <nav
      aria-label="메뉴 화면"
      className="sticky top-[94px] z-10 -mx-screen bg-white px-screen py-2 min-[480px]:top-20 md:-mx-6 md:px-6 lg:-mx-8 lg:px-8"
    >
      <div className="mx-auto flex max-w-xl gap-1 rounded-card border border-line/60 bg-surface-muted p-1">
        {TABS.map((t) => {
          const analysis = pathname === '/menu/analysis' || pathname.startsWith('/menu/analysis/')
          const on = t.to === '/menu' ? !analysis : analysis
          return (
            <Link
              key={t.to}
              to={t.to}
              replace
              aria-current={on ? 'page' : undefined}
              className={`flex min-h-11 min-w-0 flex-1 items-center justify-center rounded-input px-2 text-center text-[12px] transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue sm:text-label ${
                on ? 'bg-white font-bold text-woori-deep shadow-sm' : 'font-medium text-ink-sub hover:bg-woori-tint hover:text-woori-deep'
              }`}
            >
              {t.label}
            </Link>
          )
        })}
      </div>
    </nav>
  )
}
