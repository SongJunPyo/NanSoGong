import { HeaderNotifications } from '@/components/home/HomeNotifications'
import HeaderDate from '@/components/common/HeaderDate'
import { useStoreWeather } from '@/hooks/useStoreWeather'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'

/** 모든 주요 탭이 같은 날짜·날씨·알림을 사용하며 날씨는 홈 통합 조회와 독립된다. */
export default function HeaderContext() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const storeId = useStoreSelection((state) => state.storeId)
  const query = useStoreWeather()
  const weather = query.isError ? null : query.data
  const ready = Boolean(memberId && storeId)
  const error = !ready ? '매장을 먼저 선택해 주세요.'
    : query.isError ? query.error.message
      : !query.isPending && !weather?.forecast ? '날씨 예보를 확인하지 못했어요.' : null

  return <>
    <HeaderDate weather={weather} pending={ready && (query.isPending || (query.isFetching && Boolean(error)))} error={error} onRetry={ready ? () => query.refetch() : undefined} />
    <HeaderNotifications />
  </>
}
