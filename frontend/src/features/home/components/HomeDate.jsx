import { Cloud, CloudRain, CloudSnow, Sun } from 'lucide-react'
import { formatStoreDate } from '@/utils/format'
import { weatherNow } from '@/features/weather/weatherView'

const ICON = {
  sun: { icon: Sun, color: 'text-weather-sun' },
  rain: { icon: CloudRain, color: 'text-weather-rain' },
  cloud: { icon: Cloud, color: 'text-weather-cloud' },
  snow: { icon: CloudSnow, color: 'text-weather-cloud' },
}

/** 홈 overview 응답의 예보만 재사용한다. 헤더에서 날씨를 중복 조회하지 않는다. */
export default function HomeDate({ weather }) {
  const w = weatherNow(weather)
  const icon = w && (ICON[w.kind] ?? ICON.cloud)
  return (
    <span className="flex shrink-0 flex-col items-end leading-tight sm:flex-row sm:items-center sm:gap-2">
      <span className="num text-[13px] font-bold whitespace-nowrap text-ink sm:text-[17px] lg:text-[18px]">{formatStoreDate()}</span>
      {w && (
        <span
          className="flex items-center gap-1 text-[12px] font-medium whitespace-nowrap text-ink-sub sm:text-label"
          role="img"
          aria-label={`${w.mock ? '시연 날씨' : '날씨 예보'} ${w.label} ${w.temp}${w.rain !== null ? ` · 강수확률 ${w.rain}%` : ''}`}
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
