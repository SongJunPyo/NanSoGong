import { Link, useLocation } from 'react-router-dom'
import { SALES_TAB_LABELS, SALES_TABS } from '@/features/sales/constants'

/** 매출 세 화면 공통 탭 — 재고 탭(InventoryTabs)과 같은 모양 · 크기, 스크롤해도 헤더 바로 아래에 고정 */
export default function SalesTabs() {
  const { pathname } = useLocation()
  const active = pathname.startsWith('/sales/costs') ? 1 : pathname.startsWith('/sales/promotions') ? 2 : 0

  return (
    <nav
      aria-label="매출 화면"
      className="sticky top-[60px] z-10 -mx-screen bg-white px-screen py-2 md:-mx-6 md:px-6 lg:top-20 lg:-mx-8 lg:px-8"
    >
      <div className="mx-auto flex max-w-xl gap-1 rounded-input bg-surface-muted p-1">
        {SALES_TAB_LABELS.map((label, index) => {
          const on = active === index
          return (
            <Link
              key={label}
              to={SALES_TABS[index]}
              replace
              aria-current={on ? 'page' : undefined}
              className={`flex min-h-11 min-w-0 flex-1 items-center justify-center rounded-[9px] px-1 text-center text-label focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue ${
                on ? 'bg-white font-bold text-woori-deep shadow-sm' : 'font-medium text-ink-sub hover:text-ink'
              }`}
            >
              {label}
            </Link>
          )
        })}
      </div>
    </nav>
  )
}
