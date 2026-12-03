import { useLocation } from 'react-router-dom'
import SectionTabs from '@/components/common/SectionTabs'

const TABS = [{ label: '매출', to: '/finance' }, { label: '자금', to: '/finance/funds' }]

export default function FinanceTabs() {
  const { pathname } = useLocation()
  return <SectionTabs label="금융 화면" items={TABS} active={pathname.startsWith('/finance/funds') ? '/finance/funds' : '/finance'} />
}
