import { useLocation } from 'react-router-dom'
import SectionTabs from '@/components/common/SectionTabs'
import { tabMatchesPath } from '@/utils/navigation'

const TABS = [{ label: '혜택 만들기', to: '/benefits' }, { label: '혜택 성과', to: '/benefits/performance' }]

export default function BenefitsTabs() {
  const { pathname } = useLocation()
  const performance = tabMatchesPath({ to: '/benefits/performance', also: ['/sales/promotions'] }, pathname)
  return <SectionTabs label="혜택 화면" items={TABS} active={performance ? '/benefits/performance' : '/benefits'} />
}
