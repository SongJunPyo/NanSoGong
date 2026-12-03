import { useQuery } from '@tanstack/react-query'
import { useCashflow } from '@/features/sales/queries'
import { financeCalendarRange } from './financeModel'
import { getFinancePreview } from '@/api/finance'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'

export function useFinancePreview(days) {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  return useQuery({
    queryKey: ['finance', 'preview', memberId, epoch, storeId, days],
    queryFn: () => getFinancePreview(days),
    enabled: Boolean(memberId && storeId),
    staleTime: Infinity,
    retry: false,
  })
}

/** 기존 입출금 화면과 같은 서버 API·회원/세션/매장/기간 캐시를 공유한다. */
export function useFinanceCalendar(month) {
  return useCashflow(financeCalendarRange(month))
}
