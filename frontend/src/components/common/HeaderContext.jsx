import { HeaderNotifications } from '@/components/home/HomeNotifications'
import HeaderDate from '@/components/common/HeaderDate'
import { useStoreWeather } from '@/hooks/useStoreWeather'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import { useStoreDetails } from '@/hooks/useStoreSettings'
import { weatherLocality } from '@/utils/weather'

/** 모든 주요 탭이 같은 날짜·날씨·알림을 사용하며 날씨는 홈 통합 조회와 독립된다. */
export default function HeaderContext() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const sessionEpoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  return <>
    <StoreHeaderWeather key={`weather:${memberId}:${sessionEpoch}:${storeId}`} storeId={storeId} ready={Boolean(memberId && storeId)} />
    <HeaderNotifications key={`notifications:${memberId}:${sessionEpoch}:${storeId}`} />
  </>
}

function StoreHeaderWeather({ ready, storeId }) {
  const query = useStoreWeather()
  const store = useStoreDetails(storeId)
  const weather = query.isError ? null : query.data
  const error = !ready ? '매장을 먼저 선택해 주세요.'
    : query.isError ? query.error.message
      : !query.isPending && !weather?.forecast ? '날씨 예보를 확인하지 못했어요.' : null

  return <HeaderDate weather={weather} locality={weatherLocality(store.isError ? null : store.data?.address)} pending={ready && (query.isPending || (query.isFetching && Boolean(error)))} error={error} onRetry={ready ? () => query.refetch() : undefined} />
}
