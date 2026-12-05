import { Screen } from '@/components/common/layout'
import { Eyebrow, H1 } from '@/components/common/ui'
import WeatherDetail from '@/features/weather/components/WeatherDetail'

/** 12 날씨·수요 예측 — 홈에서는 같은 내용을 팝업으로 연다 */
export default function WeatherPage() {
  return (
    <Screen title="날씨·수요 예측">
      <Eyebrow>매장 주소 기준 · 기상청 예보</Eyebrow>
      <H1>오늘부터 7일 날씨 예보</H1>
      <WeatherDetail />
    </Screen>
  )
}
