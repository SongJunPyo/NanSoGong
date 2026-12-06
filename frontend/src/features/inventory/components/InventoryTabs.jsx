import { Link, useLocation } from 'react-router-dom'

const TABS = [
  { label: '재고 관리', to: '/inventory' },
  { label: '발주 현황', to: '/orders' },
]

/** 재고 두 화면 공통 탭 (입고 확인은 발주 현황의 발주 카드에서 연다) — 메뉴 화면(MenuTabs)과 같은 모양, 스크롤해도 헤더 바로 아래에 고정.
 * z-30: 목록 안의 relative z-10 버튼([발주 신청] · '메뉴 레시피에 넣으러 가기')이 스크롤로 겹쳐도 탭이 위에서 눌린다 */
export default function InventoryTabs() {
  const { pathname } = useLocation()
  return (
    <nav
      aria-label="재고 화면"
      className="sticky top-0 z-30 -mx-screen bg-white px-screen py-1 md:-mx-6 md:px-6 lg:-mx-8 lg:px-8"
    >
      <div className="segmented-control mx-auto flex max-w-xl gap-1 rounded-card bg-surface-muted p-1">
        {TABS.map((t) => {
          const on = pathname === t.to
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
