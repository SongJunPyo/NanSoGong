import { Cloud, CloudRain, CloudSnow, Sun } from 'lucide-react'
import { Card, P } from '@/components/common/ui'
import { useWeekForecast } from '@/features/weather/queries'
import { weeklyWeatherDays } from '@/utils/weather'

const ICONS = {
  sun: [Sun, 'text-weather-sun'],
  rain: [CloudRain, 'text-weather-rain'],
  cloud: [Cloud, 'text-weather-cloud'],
  snow: [CloudSnow, 'text-weather-cloud'],
}

/** 캘린더와 같은 실제 7일 예보. 중기예보는 시간별 기온으로 오해하지 않도록 구분한다. */
export default function WeeklyForecast() {
  const query = useWeekForecast()
  const days = weeklyWeatherDays(query.data, query.today, { failed: query.isError })
  const available = days.filter((day) => day.forecast).length
  const mock = query.data?.mock === true
  const notice = query.isPending ? '7일 날씨 예보를 불러오고 있어요.'
    : query.isError ? query.error.message
      : mock ? '날씨 API가 시연 모드예요. 실제 예보를 아직 받지 못했어요.'
        : available === 0 ? '실제 날씨 예보를 아직 받지 못했어요.'
          : available < 7 ? '일부 날짜의 예보를 아직 받지 못했어요.' : null
  const notices = !query.isError && !mock ? query.data?.notices ?? [] : []

  return <Card tone="line">
    <h3 className="mb-3 text-label font-bold text-ink">오늘부터 7일 날씨</h3>
    <ul aria-label="매장 주소 기준 7일 날씨 예보" aria-busy={query.isFetching} className="grid min-w-0 grid-cols-7 gap-1">
      {days.map(({ date, weekday, forecast, description }, index) => {
        const [Icon, color] = ICONS[forecast?.kind] ?? ICONS.cloud
        return <li key={date} aria-label={`${date} ${description}`} title={description} className="flex min-w-0 flex-col items-center gap-1.5 text-center">
          <span className={`text-[11px] ${index === 0 ? 'font-bold text-woori-deep' : 'text-ink-sub'}`}>{weekday}</span>
          <span className="num text-[10px] text-ink-sub">{Number(date.slice(5, 7))}/{Number(date.slice(8))}</span>
          {forecast ? <Icon size={22} aria-hidden="true" className={color} /> : <span aria-hidden="true" className="grid size-[22px] place-items-center text-ink-mute">—</span>}
          <span className="num text-[13px] font-bold text-ink">{forecast?.temp ?? '—'}</span>
        </li>
      })}
    </ul>
    <div className="mt-3 flex flex-col gap-1.5">
      {notice && <p role={query.isError ? 'alert' : 'status'} className="text-caption text-ink-sub">{notice}</p>}
      {!query.isPending && (query.isError || available < 7) && <button type="button" aria-label="날씨 다시 조회" disabled={query.isFetching} onClick={() => query.refetch()} className="min-h-9 self-start rounded-md px-2 text-caption font-bold text-woori-deep hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-woori-blue disabled:opacity-50">{query.isFetching ? '조회 중…' : '날씨 다시 조회'}</button>}
      {available > 0 && <P tone="mute" small>매장 주소 기준 · 기상청 단기·중기예보</P>}
      {days.some((day) => day.forecast && day.midterm) && <P tone="mute" small>중기예보는 광역 구역의 오후 예보예요. 중기 기온은 아직 연결되지 않았어요.</P>}
      {notices.map((text, index) => <P key={index} tone="mute" small>{text}</P>)}
    </div>
  </Card>
}
