import { useQuery } from '@tanstack/react-query'
import { useStoreSelection } from '@/store/useStoreSelection'
import * as mock from './mock'
export { useStoreWeather, useWeatherNow } from '@/hooks/useStoreWeather'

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
