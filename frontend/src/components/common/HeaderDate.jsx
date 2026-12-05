import { Cloud, CloudOff, CloudRain, CloudSnow, LoaderCircle, Sun } from 'lucide-react'
import { formatStoreDate } from '@/utils/format'
import { weatherNow } from '@/utils/weather'

const ICON = {
  sun: { icon: Sun, color: 'text-weather-sun' },
  rain: { icon: CloudRain, color: 'text-weather-rain' },
  cloud: { icon: Cloud, color: 'text-weather-cloud' },
  snow: { icon: CloudSnow, color: 'text-weather-cloud' },
}

/** 주요 탭에서 같은 매장 예보를 재사용하고 미수신을 빈칸이나 가짜 날씨로 바꾸지 않는다. */
export default function HeaderDate({ weather, pending = false, error, onRetry, onWeatherOpen, weatherOpen = false }) {
  return (
    <span className="inline-flex shrink-0 items-center gap-1 leading-tight sm:gap-2">
      <span className="num text-[13px] font-bold whitespace-nowrap text-ink sm:text-[17px] lg:text-[18px]">{formatStoreDate()}</span>
      <span aria-hidden="true" className="text-[12px] text-line">|</span>
      <HeaderWeather weather={weather} pending={pending} error={error} onRetry={onRetry} onOpen={onWeatherOpen} open={weatherOpen} />
    </span>
  )
}

function HeaderWeather({ weather, pending, error, onRetry, onOpen, open }) {
  const w = weatherNow(weather)
  if (onOpen) {
    const icon = ICON[w?.kind] ?? ICON.cloud
    const Icon = pending ? LoaderCircle : error || !w ? CloudOff : icon.icon
    const label = pending ? '날씨 조회 중' : error || !w ? '날씨 확인 필요' : `${w.mock ? '시연 날씨' : '날씨 예보'} ${w.label} ${w.temp}${w.rain !== null ? ` · 강수확률 ${w.rain}%` : ''}`
    return <button type="button" onClick={onOpen} aria-label={`AI 날씨 분석, ${label}`} aria-haspopup="dialog" aria-expanded={open}
      className="assistant-action group relative inline-flex min-h-11 cursor-pointer items-center gap-1 rounded-lg px-1 text-[12px] font-medium whitespace-nowrap text-ink-sub hover:bg-white/80 focus-visible:outline-2 focus-visible:outline-woori-blue sm:text-label">
      <Icon size={15} aria-hidden="true" className={`${pending ? 'animate-spin' : 'transition-transform duration-150 group-hover:scale-115 group-focus-visible:scale-115'} ${error || !w ? 'text-ink-sub' : icon.color}`} />
      <span className="num" aria-hidden="true">{pending ? '조회 중' : error || !w ? '날씨' : w.temp}</span>
      {w?.mock && !error && <span aria-hidden="true" className="rounded bg-surface-muted px-1 text-[10px] font-bold text-ink-mute">시연</span>}
      {!open && <span aria-hidden="true" className="pointer-events-none absolute top-full left-1/2 z-40 mt-1 -translate-x-1/2 whitespace-nowrap rounded-md bg-ink px-2 py-0.5 text-[11px] font-bold text-white opacity-0 transition-opacity group-hover:opacity-100 group-focus-visible:opacity-100">AI 날씨 분석</span>}
    </button>
  }
  if (pending) return <span role="status" className="flex items-center gap-1 text-[11px] whitespace-nowrap text-ink-sub sm:text-caption"><LoaderCircle size={13} className="animate-spin" aria-hidden="true" />날씨 조회 중</span>
  if (error || !w) {
    if (!onRetry) return <span title={error} className="text-[11px] whitespace-nowrap text-ink-sub sm:text-caption">날씨 확인 필요</span>
    const reason = error ?? '예보 값이 없어요.'
    return <button type="button" onClick={onRetry} aria-label={`날씨 다시 조회, ${reason}`} title={reason} className="flex min-h-6 items-center gap-1 rounded text-[11px] whitespace-nowrap text-ink-sub hover:text-woori-deep focus-visible:outline-2 focus-visible:outline-woori-blue sm:text-caption"><CloudOff size={13} aria-hidden="true" />날씨 재시도</button>
  }
  const icon = ICON[w.kind] ?? ICON.cloud
  return (
    <span
      className="flex items-center gap-1 text-[12px] font-medium whitespace-nowrap text-ink-sub sm:text-label"
      role="img"
      aria-label={`${w.mock ? '시연 날씨' : '날씨 예보'} ${w.label} ${w.temp}${w.rain !== null ? ` · 강수확률 ${w.rain}%` : ''}`}
      title={`${w.at ? `${w.at} 예보 · ` : ''}${w.label}${w.rain !== null ? ` · 강수확률 ${w.rain}%` : ''} (${w.mock ? '시연 값 · 실제 날씨 아님' : '기상청'})`}
    >
      <icon.icon size={15} aria-hidden="true" className={icon.color} />
      <span className="num" aria-hidden="true">{w.temp}</span>
      {w.mock && <span aria-hidden="true" className="rounded bg-surface-muted px-1 text-[10px] font-bold text-ink-mute">시연</span>}
    </span>
  )
}
