import { useEffect, useState } from 'react'
import { Link, useLocation } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { todayDateKey } from '@/utils/format'
import { useStoreScope } from '@/hooks/useStoreScope'
import FinanceTabs from '../components/FinanceTabs'
import { FINANCE_ACTION } from '../fundsPlanModel'
import FinanceDemoContent from '../components/FinanceDemoContent'

export default function FinancePage() {
  const calendarOnly = useLocation().pathname === '/finance/funds/calendar'
  const { memberId, epoch, storeId } = useStoreScope()
  const [today, setToday] = useState(todayDateKey)
  useEffect(() => { const timer = setInterval(() => setToday(todayDateKey()), 30000); return () => clearInterval(timer) }, [])
  return <Screen title={calendarOnly ? '자금 흐름 캘린더' : '금융'} back={calendarOnly} backTo="/finance/funds" tab wide compact>
    {!calendarOnly && <FinanceTabs />}
    {memberId && storeId ? <FinanceDemoContent key={`${memberId}:${epoch}:${storeId}:${today}`} today={today} calendarOnly={calendarOnly} /> : <div className="rounded-card bg-surface-muted p-5"><p>자금 화면을 볼 매장을 먼저 선택해 주세요.</p><Link to="/" className={FINANCE_ACTION}>홈에서 매장 선택</Link></div>}
  </Screen>
}
