import { Link } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Card, P } from '@/components/common/ui'
import SalesTabs from '@/features/sales/components/SalesTabs'
import SalesCalendar from '@/features/sales/components/SalesCalendar'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'

/** 기존 캘린더 바로가기 주소도 같은 매출 캘린더를 사용한다. 매장이 바뀌면 고른 달 · 날짜를 처음으로 되돌린다. */
export default function SalesCalendarPage() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  return (
    <Screen title="매출 캘린더" tab wide>
      <SalesTabs />
      {!memberId ? <Card><P>로그인 후 매출을 조회할 수 있어요.</P><Link to="/login" className="font-bold text-woori-deep">로그인하기</Link></Card>
        : !storeId ? <Card><P>매출을 조회할 매장을 먼저 선택해 주세요.</P><Link to="/" className="font-bold text-woori-deep">홈에서 매장 선택</Link></Card>
          : <SalesCalendar key={`${memberId}:${epoch}:${storeId}`} />}
    </Screen>
  )
}
