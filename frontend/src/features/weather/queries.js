import { useQuery } from '@tanstack/react-query'
import { useStoreSelection } from '@/store/useStoreSelection'
import * as mock from './mock'
import { getStoreWeather } from '@/api/weather'
import { weatherNow } from './weatherView'

// TODO 서버 API가 생기면 queryFn 을 api.js 함수로 바꾼다 (화면 코드는 그대로)
//   예) queryFn: () => getInventory(storeId)
// queryKey 에 storeId 를 넣어 매장별로 캐시를 나눈다 (useStoreSelection 주석 참고)
const useMockQuery = (key, data) => {
  const storeId = useStoreSelection((s) => s.storeId)
  return useQuery({ queryKey: [...key, storeId], queryFn: async () => data, initialData: data })
}

// 주간 예보 · 날씨별 판매는 아직 API 가 없어 시연 값이다 (백엔드 날씨 API 는 지금 시각 예보 하나만 준다)
export const useWeekForecast = () => useMockQuery(['weather', 'weekForecast'], mock.weekForecast)
export const useDemandByWeather = () => useMockQuery(['weather', 'demandByWeather'], mock.demandByWeather)

/**
 * 매장 주소 기준 실제 날씨 예보 (백엔드 → 기상청). 10분 동안은 다시 부르지 않는다 (서버도 10분 캐시)
 *   data: WeatherResponse { forecast: { forecastAt, temperatureC, sky, precipitationType, precipitationProbability } }
 *   화면은 useWeatherNow() 를 쓴다
 */
export const useStoreWeather = () => {
  const storeId = useStoreSelection((s) => s.storeId)
  return useQuery({
    queryKey: ['weather', 'store', storeId],
    queryFn: ({ signal }) => getStoreWeather(storeId, { signal }),
    enabled: Boolean(storeId),
    staleTime: 10 * 60 * 1000,
    retry: 1,
  })
}

/**
 * 화면용 지금 날씨 — { w, isError, isPending }
 *   w: weatherNow 결과 (label · temp · rain · source …). 불러오는 중 · 실패(다시 불러오기 실패 포함)면 null → 화면은 날씨를 뺀다
 */
export const useWeatherNow = () => {
  const q = useStoreWeather()
  return { w: weatherNow(q.data, { failed: q.isError }), isError: q.isError, isPending: q.isPending }
}
