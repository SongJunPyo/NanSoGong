import { Cloud, CloudRain, CloudSnow, Sun } from 'lucide-react'
import { formatStoreDate } from '@/utils/format'
import { useWeekForecast } from '@/features/weather/queries'

const WEATHER = {
  sun: { icon: Sun, label: '맑음', color: 'text-weather-sun' },
  rain: { icon: CloudRain, label: '비', color: 'text-weather-rain' },
  cloud: { icon: Cloud, label: '흐림', color: 'text-weather-cloud' },
  snow: { icon: CloudSnow, label: '눈', color: 'text-weather-cloud' },
}

/**
 * 홈 헤더 날짜 + 오늘 날씨 — 알림 버튼 왼쪽
 *   휴대폰: 날짜 아래에 날씨를 작게 쌓아 제목('오늘의 매장 운영') 자리를 남긴다 · 넓은 화면: '11.30 월 · ☀ 8°' 한 줄
 *   날씨는 주간 예보(useWeekForecast)의 첫 칸(오늘). 눌러서 자세히 보는 건 홈 할 일의 날씨 줄이 맡는다
 */
export default function HomeDate() {
  const { data: week } = useWeekForecast()
  const today = week?.[0]
  const w = today && (WEATHER[today.w] ?? WEATHER.cloud)
  return (
    <span className="flex shrink-0 flex-col items-end leading-tight sm:flex-row sm:items-center sm:gap-2">
      <span className="num text-[13px] font-bold whitespace-nowrap text-ink sm:text-[17px] lg:text-[18px]">{formatStoreDate()}</span>
      {w && (
        <span className="flex items-center gap-1 text-[12px] font-medium whitespace-nowrap text-ink-sub sm:text-label" aria-label={`오늘 날씨 ${w.label} ${today.t}`}>
          <span aria-hidden="true" className="hidden text-line sm:inline">|</span>
          <w.icon size={15} aria-hidden="true" className={w.color} />
          <span className="num" aria-hidden="true">{today.t}</span>
        </span>
      )}
    </span>
  )
}
