import { useEffect, useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { useStoreWeeklyWeather } from '@/hooks/useStoreWeather'
import { useStoreSelection } from '@/store/useStoreSelection'
import { todayDateKey } from '@/utils/format'
import * as mock from './mock'
export { useStoreWeather, useWeatherNow } from '@/hooks/useStoreWeather'

// TODO 서버 API가 생기면 queryFn 을 api.js 함수로 바꾼다 (화면 코드는 그대로)
//   예) queryFn: () => getInventory(storeId)
// queryKey 에 storeId 를 넣어 매장별로 캐시를 나눈다 (useStoreSelection 주석 참고)
const useMockQuery = (key, data) => {
  const storeId = useStoreSelection((s) => s.storeId)
  return useQuery({ queryKey: [...key, storeId], queryFn: async () => data, initialData: data })
}

// 홈 캘린더와 같은 회원·세션·매장·한국 날짜의 7일 예보 캐시를 공유한다.
export function useWeekForecast() {
  const [today, setToday] = useState(todayDateKey)
  useEffect(() => {
    const timer = setInterval(() => setToday(todayDateKey()), 60_000)
    return () => clearInterval(timer)
  }, [])
  return { ...useStoreWeeklyWeather(today), today }
}

// 날씨별 판매 집계 API는 아직 없어 수요·운영 제안만 시연 값으로 남긴다.
export const useDemandByWeather = () => useMockQuery(['weather', 'demandByWeather'], mock.demandByWeather)
