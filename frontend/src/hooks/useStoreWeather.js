import { useQuery } from '@tanstack/react-query'
import { getStoreWeather } from '@/api/weather'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import { weatherNow } from '@/utils/weather'

/** 홈 통합 조회와 독립된 매장 날씨. 헤더·날씨 화면은 같은 10분 캐시를 공유한다. */
export function useStoreWeather() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const sessionEpoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  return useQuery({
    queryKey: ['weather', 'store', storeId, memberId, sessionEpoch],
    queryFn: ({ signal }) => getStoreWeather(storeId, { signal }),
    enabled: Boolean(memberId && storeId),
    staleTime: 10 * 60 * 1000,
    retry: 1,
  })
}

export function useWeatherNow() {
  const query = useStoreWeather()
  return { w: weatherNow(query.data, { failed: query.isError }), isError: query.isError, isPending: query.isPending }
}
