import { useQuery } from '@tanstack/react-query'
import { getFinanceCalendar, getFinancePreview } from '@/api/finance'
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

export function useFinanceCalendar(month) {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  return useQuery({
    queryKey: ['finance', 'calendar', memberId, epoch, storeId, month],
    queryFn: () => getFinanceCalendar(month),
    enabled: Boolean(memberId && storeId),
    staleTime: Infinity,
    retry: false,
  })
}
