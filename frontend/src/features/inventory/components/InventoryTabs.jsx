import { Link, useLocation } from 'react-router-dom'

const TABS = [
  { label: '재고 관리', to: '/inventory' },
  { label: '발주 현황', to: '/orders' },
]

/** 재고 두 화면 공통 탭. 메뉴 화면(MenuTabs)과 같은 모양으로 본문과 함께 스크롤한다. */
export default function InventoryTabs() {
  const { pathname } = useLocation()
  return (
    <nav
      aria-label="재고 화면"
      className="py-1"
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
