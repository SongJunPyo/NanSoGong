import { Link, useLocation } from 'react-router-dom'
import SectionTabs from '@/components/common/SectionTabs'
import { activeTabForPath } from '@/utils/navigation'

const TABS = [{ label: '매출', to: '/finance' }, { label: '자금', to: '/finance/funds' }]
const DETAIL_LINKS = [
  { label: '매출 분석', to: '/sales/costs' },
  { label: '비용 관리', to: '/sales/costs/manage' },
  { label: '실제 입출금', to: '/sales/cashflow' },
]

export default function FinanceTabs() {
  const { pathname } = useLocation()
  const detail = activeTabForPath(DETAIL_LINKS, pathname)
  return <>
    <SectionTabs label="금융 화면" items={TABS} active={pathname.startsWith('/finance/funds') ? '/finance/funds' : '/finance'} />
    <nav aria-label="금융 상세 조회" className="grid grid-cols-3 gap-2">
      {DETAIL_LINKS.map((item) => <Link key={item.to} to={item.to} aria-current={detail?.to === item.to ? 'page' : undefined}
        className={`flex min-h-11 min-w-0 items-center justify-center rounded-input border px-2 py-2 text-center text-caption font-bold break-keep focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue ${detail?.to === item.to ? 'border-woori-blue bg-woori-tint text-woori-deep' : 'border-line bg-white text-woori-deep hover:bg-woori-tint'}`}>
        {item.label}
      </Link>)}
    </nav>
  </>
}
