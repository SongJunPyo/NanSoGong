import { Cloud, CloudRain, CloudSnow, Sun } from 'lucide-react'
import { formatStoreDate } from '@/utils/format'
import { useWeatherNow } from '@/features/weather/queries'

const ICON = {
  sun: { icon: Sun, color: 'text-weather-sun' },
  rain: { icon: CloudRain, color: 'text-weather-rain' },
  cloud: { icon: Cloud, color: 'text-weather-cloud' },
  snow: { icon: CloudSnow, color: 'text-weather-cloud' },
}

/**
 * 홈 헤더 날짜 + 지금 날씨 — 알림 버튼 왼쪽
 *   휴대폰: 날짜 아래에 날씨를 작게 쌓아 제목('오늘의 매장 운영') 자리를 남긴다 · 넓은 화면: '11.30 월 | ☀ 8°' 한 줄
 *   날씨는 백엔드 날씨 API(매장 주소 · 기상청 단기예보, 지금과 가장 가까운 시각). 불러오는 중 · 실패(다시 불러오기 실패 포함)면 날씨만 뺀다
 *   서버가 목업 값(mock=true)을 주면 '시연'을 붙여 실제 날씨와 구분한다
 */
export default function HomeDate() {
  const { w } = useWeatherNow()
  const icon = w && (ICON[w.kind] ?? ICON.cloud)
  return (
    <span className="flex shrink-0 flex-col items-end leading-tight sm:flex-row sm:items-center sm:gap-2">
      <span className="num text-[13px] font-bold whitespace-nowrap text-ink sm:text-[17px] lg:text-[18px]">{formatStoreDate()}</span>
      {w && (
        <span
          className="flex items-center gap-1 text-[12px] font-medium whitespace-nowrap text-ink-sub sm:text-label"
          role="img"
          aria-label={`${w.mock ? '시연 날씨' : '지금 날씨'} ${w.label} ${w.temp}${w.rain !== null ? ` · 강수확률 ${w.rain}%` : ''}`}
          title={`${w.at ? `${w.at} 예보 · ` : ''}${w.label}${w.rain !== null ? ` · 강수확률 ${w.rain}%` : ''} (${w.mock ? '시연 값 · 실제 날씨 아님' : '기상청'})`}
        >
          <span aria-hidden="true" className="hidden text-line sm:inline">|</span>
          <icon.icon size={15} aria-hidden="true" className={icon.color} />
          <span className="num" aria-hidden="true">{w.temp}</span>
          {w.mock && <span aria-hidden="true" className="rounded bg-surface-muted px-1 text-[10px] font-bold text-ink-mute">시연</span>}
        </span>
      )}
    </span>
  )
}
