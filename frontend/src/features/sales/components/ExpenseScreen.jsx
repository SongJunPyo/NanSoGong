import { Link } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import SalesTabs from './SalesTabs'

/** 비용 입력과 조회 상태를 회원 · 세션 · 매장 전환 시 함께 초기화한다. */
export default function ExpenseScreen({ title, children }) {
  const memberId = useAuthStore((s) => s.user?.memberId)
  const epoch = useAuthStore((s) => s.sessionEpoch)
  const storeId = useStoreSelection((s) => s.storeId)
  return <Screen title="매출" tab wide compact>
    <SalesTabs />
    <h2 className="text-h2 font-bold text-ink">{title}</h2>
    {!memberId ? <p>로그인 후 비용을 관리할 수 있어요. <Link to="/login" className="font-bold text-woori-deep">로그인하기</Link></p>
      : !storeId ? <p>비용을 관리할 매장을 선택해 주세요. <Link to="/" className="font-bold text-woori-deep">홈으로</Link></p>
        : <div key={`${memberId}:${epoch}:${storeId}`} className="flex min-w-0 flex-col gap-5">{children}</div>}
  </Screen>
}
