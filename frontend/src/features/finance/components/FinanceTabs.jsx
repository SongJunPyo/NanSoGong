import { useLocation } from 'react-router-dom'
import SectionTabs from '@/components/common/SectionTabs'

const TABS = [{ label: '매출', to: '/finance' }, { label: '자금', to: '/finance/funds' }]

export default function FinanceTabs() {
  const { pathname } = useLocation()
  return <div className="contents [&_a]:cursor-pointer [&_a]:transition [&_a]:duration-150 [&_a]:hover:bg-woori-tint [&_a]:hover:font-bold [&_a]:hover:text-woori-deep [&_a]:focus-visible:bg-woori-tint [&_a]:active:scale-[0.98]">
    <SectionTabs label="금융 화면" items={TABS} active={pathname.startsWith('/finance/funds') ? '/finance/funds' : '/finance'} />
  </div>
}
