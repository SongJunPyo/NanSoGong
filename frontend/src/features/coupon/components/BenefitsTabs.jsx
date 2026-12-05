import { useLocation } from 'react-router-dom'
import SectionTabs from '@/components/common/SectionTabs'
import { tabMatchesPath } from '@/utils/navigation'

const TABS = [{ label: '쿠폰 생성', to: '/benefits' }, { label: '쿠폰 관리', to: '/benefits/performance' }]

export default function BenefitsTabs() {
  const { pathname } = useLocation()
  const performance = tabMatchesPath({ to: '/benefits/performance', also: ['/sales/promotions'] }, pathname)
  return <SectionTabs label="쿠폰 화면" items={TABS} active={performance ? '/benefits/performance' : '/benefits'} />
}
