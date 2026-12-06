import { useEffect, useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { Dialog } from 'radix-ui'
import { ChevronDown, Cloud, CloudRain, CloudSnow, Plus, RefreshCw, Sun, X } from 'lucide-react'
import { useIsDesktop } from '@/hooks/useViewport'
import { useStoreWeeklyWeather } from '@/hooks/useStoreWeather'
import { getHomeEventsForDate } from '@/utils/home'
import { formatCalendarDate, todayDateKey } from '@/utils/format'
import { weatherView } from '@/utils/weather'
import { useHomeCalendar, useLocalHomeEvents } from '@/features/home/queries'
import { calendarEvents, calendarNotices } from '@/features/home/homeModel'
import { CALENDAR_CATEGORIES, calendarCategory, EVENT_DURATIONS, filterCalendarEvents } from '@/features/home/calendarModel'
import HomeCalendarEventForm from './HomeCalendarEventForm'

const WEEKDAYS = ['일', '월', '화', '수', '목', '금', '토']
const WEATHER_ICONS = { sun: [Sun, 'text-weather-sun'], cloud: [Cloud, 'text-weather-cloud'], rain: [CloudRain, 'text-weather-rain'], snow: [CloudSnow, 'text-weather-cloud'] }
const shiftDay = (key, offset) => {
  const date = new Date(`${key}T00:00:00Z`)
  date.setUTCDate(date.getUTCDate() + offset)
  return date.toISOString().slice(0, 10)
}

/** 오늘부터 7일만 표시한다. 기간이 걸친 월의 기존 API·캐시를 재사용한다. */
export default function HomeCalendar() {
  const [today, setToday] = useState(todayDateKey)
  useEffect(() => {
    const timer = setInterval(() => setToday(todayDateKey()), 60_000)
    return () => clearInterval(timer)
  }, [])
  const [duration, setDuration] = useState('ALL')
  const [selected, setSelected] = useState(today)
  const [popupOpen, setPopupOpen] = useState(false)
  const [feedback, setFeedback] = useState('')
  const requestSequence = useRef(0)
  const weekStart = today
  const days = Array.from({ length: 7 }, (_, index) => shiftDay(weekStart, index))
  const selectedDate = days.includes(selected) ? selected : today
  const [year, month] = weekStart.split('-').map(Number)
  const [endYear, endMonth] = days[6].split('-').map(Number)
  const query = useHomeCalendar({ year, month, radiusMeters: 1000 })
  const endQuery = useHomeCalendar({ year: endYear, month: endMonth, radiusMeters: 1000 })
  const calendarQueries = weekStart.slice(0, 7) === days[6].slice(0, 7) ? [query] : [query, endQuery]
  const weather = useStoreWeeklyWeather(today)
  const local = useLocalHomeEvents()
  const fetching = calendarQueries.some((item) => item.isFetching)
  const failure = calendarQueries.find((item) => item.isError)
  const failed = Boolean(failure)
  const calendarData = calendarQueries.flatMap((item) => item.data ? [item.data] : [])
  const feedbackText = failed ? `일부 일정을 불러오지 못했어요. ${failure.error.message}${calendarData.length ? ' 받은 일정은 계속 표시해요.' : ''}` : feedback
  const remoteEvents = [...new Map(calendarData.flatMap(calendarEvents).map((event) => [event.id, event])).values()]
  const events = filterCalendarEvents([...remoteEvents, ...(local.data ?? [])], duration)
  const notices = [...new Set(calendarData.flatMap(calendarNotices))]
  const selectedQuery = selectedDate.slice(0, 7) === weekStart.slice(0, 7) ? query : endQuery
  const forecasts = new Map(!weather.isError && weather.data?.mock === false
    ? (weather.data.days ?? []).filter((day) => day.status === 'AVAILABLE').map((day) => [day.date, day]) : [])

  const openDay = (date) => {
    setSelected(date)
    setPopupOpen(true)
  }
  const refresh = async () => {
    if (fetching) return
    const sequence = ++requestSequence.current
    setFeedback('')
    const results = await Promise.all(calendarQueries.map((item) => item.refetch()))
    weather.refetch()
    if (sequence !== requestSequence.current) return
    const error = results.find((result) => result.isError)?.error
    setFeedback(error ? `새로고침하지 못했어요. ${error.message}`
      : results.every((result) => result.data?.complete) ? '새로고침 완료 · 선택한 주의 일정을 불러왔어요.' : '새로고침 완료 · 일부 출처는 확인하지 못했어요.')
  }
  const emptyText = selectedQuery.isError ? `일정을 불러오지 못했어요. ${selectedQuery.error.message}`
    : selectedQuery.isFetching && !selectedQuery.data ? '일정을 불러오고 있어요.'
      : !selectedQuery.data ? '일정을 아직 받지 못했어요.'
        : selectedQuery.data.complete === false ? '현재 받은 일정에는 없어요. 누락된 일정이 있을 수 있어요.'
          : duration === 'ALL' ? '조회된 일정이 없어요.' : '선택한 기간 분류에 해당하는 일정이 없어요.'

  return (
    <section data-coach="home-calendar" aria-labelledby="home-calendar-title" aria-busy={fetching} className="flex min-w-0 flex-col rounded-card border border-line bg-white p-4 sm:p-5">
      <h2 id="home-calendar-title" className="mb-3 text-h2 font-bold text-ink">운영 위클리 캘린더</h2>
      <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
        <div role="group" aria-label="지역 행사 기간 분류" className="flex flex-wrap gap-1">
          {[['ALL', { label: '전체' }], ...Object.entries(EVENT_DURATIONS)].map(([key, value]) => <button key={key} type="button" aria-pressed={duration === key} title={value.description} onClick={() => setDuration(key)} className={`min-h-10 rounded-chip px-3 text-caption ${duration === key ? 'bg-woori-deep font-bold text-white' : 'bg-surface-muted text-ink-sub'}`}>{value.label}</button>)}
        </div>
        <ul aria-label="일정 색상" className="flex items-center gap-3 text-[11px] text-ink-sub">
          {CALENDAR_CATEGORIES.map((category) => <li key={category.key} className="inline-flex items-center gap-1.5"><span aria-hidden="true" className={`size-2 rounded-full ${category.color}`} />{category.label}</li>)}
        </ul>
      </div>
      {fetching && <p role="status" className="sr-only">일정을 불러오고 있어요.</p>}
      {!fetching && feedbackText && <p role={failed ? 'alert' : 'status'} className={`mb-2 rounded-input p-3 text-caption ${failed ? 'bg-danger-bg text-danger' : 'bg-woori-tint text-woori-deep'}`}>{feedbackText}</p>}
      {notices.length > 0 && <ul className="mb-2 rounded-input bg-warning-bg p-3 text-caption text-amber-800">{notices.map((notice) => <li key={notice}>{notice}</li>)}</ul>}
      <div className="w-full min-w-0 rounded-input border border-line">
        <div className="w-full min-w-0">
          <div className="grid grid-cols-7 bg-surface-muted" aria-hidden="true">{days.map((date) => { const weekday = new Date(`${date}T00:00:00Z`).getUTCDay(); return <span key={date} className={`min-w-0 py-2 text-center text-[10px] font-bold sm:text-caption ${weekday === 0 ? 'text-danger' : weekday === 6 ? 'text-woori-deep' : 'text-ink-sub'}`}>{WEEKDAYS[weekday]}</span> })}</div>
          <div role="group" aria-label={`${formatCalendarDate(weekStart)}부터 ${formatCalendarDate(days[6])}까지 주간 일정`} className="grid grid-cols-7 divide-x divide-line">
            {days.map((date) => {
              const dayEvents = getHomeEventsForDate(events, date).sort((a, b) => Number(b.type === 'HOLIDAY') - Number(a.type === 'HOLIDAY'))
              const dayQuery = date.slice(0, 7) === weekStart.slice(0, 7) ? query : endQuery
              const weatherDay = forecasts.get(date)
              const forecast = weatherView(weatherDay?.forecast)
              const [WeatherIcon, weatherColor] = WEATHER_ICONS[forecast?.kind] ?? WEATHER_ICONS.cloud
              const hasForecast = Boolean(forecast)
              const period = weatherDay?.source === 'KMA_MID_TERM' ? `${weatherDay.regionName} 광역·오후 예보` : `${forecast?.at ?? ''} 예보`
              const forecastTitle = forecast ? `기상청 ${period} · ${forecast.label}${forecast.temp !== '—' ? ` ${forecast.temp}` : ''}${forecast.rain !== null ? ` · 강수확률 ${forecast.rain}%` : ''}` : ''
              const titles = dayEvents.map((event) => event.title).join(' · ')
              return <button key={date} type="button" aria-current={date === today ? 'date' : undefined} aria-label={`${date.replaceAll('-', ' ')}, ${titles || (dayQuery.data?.complete ? '확인된 일정 없음' : '일정 확인 중')}${hasForecast ? `, ${forecastTitle}` : ''}`} onClick={() => openDay(date)} className={`flex min-h-28 min-w-0 flex-col items-start gap-3 px-1 py-2 text-left hover:bg-surface-muted focus-visible:outline-2 focus-visible:outline-woori-blue sm:p-2 ${date === today ? 'bg-woori-tint ring-1 ring-inset ring-woori-blue' : 'bg-white'}`}>
                <span className="flex w-full min-w-0 flex-wrap items-center justify-between gap-0.5"><span className={`num text-[9px] font-bold whitespace-nowrap sm:text-[12px] ${date === today ? 'text-woori-deep' : dayEvents.some((event) => event.type === 'HOLIDAY') ? 'text-danger' : 'text-ink'}`}>{Number(date.slice(5, 7))}/{Number(date.slice(8))}</span>{hasForecast ? <span role="img" aria-label={forecastTitle} title={forecastTitle}><WeatherIcon size={12} aria-hidden="true" className={weatherColor} /></span> : <span aria-label="날씨 예보 미확보" title={weather.data?.days?.find((day) => day.date === date)?.message ?? '해당 날짜의 날씨를 아직 확인하지 못했어요.'} className="text-[10px] text-ink-mute">—</span>}</span>
                <span className="flex w-full flex-col gap-1.5">
                  {CALENDAR_CATEGORIES.map((category) => {
                    const count = dayEvents.filter((event) => calendarCategory(event) === category.key).length
                    return count > 0 && <span key={category.key} aria-label={`${category.label} ${count}건`} title={`${category.label} ${count}건`} className="flex min-w-0 items-center gap-1 text-[9px] text-[#384959] sm:gap-1.5 sm:text-[11px]">
                      <span aria-hidden="true" className={`size-1.5 shrink-0 rounded-full sm:size-2 ${category.color}`} />
                      <span className="num min-w-0 break-words">{count}건</span>
                    </span>
                  })}
                </span>
                {!dayQuery.data && <span className="text-[9px] text-ink-sub sm:text-[10px]">{dayQuery.isFetching ? '조회 중' : '확인 필요'}</span>}
              </button>
            })}
          </div>
        </div>
      </div>
      <div className="mt-2 flex flex-wrap items-center gap-x-2 text-[11px] text-ink-sub">
        {weather.isPending ? <span role="status">날씨 조회 중…</span>
          : weather.isError ? <><span>날씨: {weather.error.message}</span><button type="button" onClick={() => weather.refetch()} className="min-h-8 font-bold text-woori-deep">날씨 다시 조회</button></>
            : weather.data?.mock === false && weather.data?.status === 'COMPLETE' ? null
              : weather.data?.mock === false ? <span role="status">{weather.data.notices?.join(' ') || '일부 날짜의 예보를 아직 받지 못했어요.'}</span>
              : <span>실제 날씨 예보를 아직 받지 못했어요.{weather.data?.mock ? ' 현재 날씨 API는 시연 모드예요.' : ''}</span>}
      </div>
      <Dialog.Root open={popupOpen} onOpenChange={setPopupOpen}>
        <DayPopup key={popupOpen ? selectedDate : 'closed'} date={selectedDate} events={getHomeEventsForDate(events, selectedDate)} emptyText={emptyText} notices={notices} onRefresh={refresh} fetching={fetching} feedback={feedbackText} failed={failed} />
      </Dialog.Root>
    </section>
  )
}

function DayPopup({ date, events, emptyText, notices, onRefresh, fetching, feedback, failed }) {
  const desktop = useIsDesktop()
  const [adding, setAdding] = useState(false)
  const [saved, setSaved] = useState(false)
  return <Dialog.Portal>
    <Dialog.Overlay className="fixed inset-0 z-[60] bg-black/45" />
    <Dialog.Content className={`fixed z-[60] flex max-h-[85dvh] flex-col bg-white p-4 shadow-xl md:p-5 ${desktop ? 'top-1/2 left-1/2 w-[520px] -translate-x-1/2 -translate-y-1/2 rounded-card' : 'inset-x-0 bottom-0 rounded-t-[20px] pb-8'}`}>
      <div className="mb-3 flex items-center gap-2">
        <Dialog.Title className="text-h2 font-bold text-ink">{formatCalendarDate(date)}</Dialog.Title>
        <div className="ml-auto flex items-center gap-1">
          <button type="button" onClick={() => { setAdding((value) => !value); setSaved(false) }} aria-expanded={adding} className="inline-flex min-h-9 items-center gap-1 rounded-lg bg-woori-tint px-2 text-caption font-bold text-woori-deep hover:bg-woori-blue/10"><Plus size={14} aria-hidden="true" />일정 추가</button>
          <button type="button" onClick={onRefresh} disabled={fetching} aria-label="일정 새로고침" title="새로고침" className="grid size-9 shrink-0 place-items-center rounded-lg text-ink-sub hover:bg-surface-muted focus-visible:outline-2 focus-visible:outline-woori-blue disabled:opacity-50"><RefreshCw size={16} aria-hidden="true" className={fetching ? 'animate-spin' : ''} /></button>
          <Dialog.Close aria-label="닫기" className="grid size-9 shrink-0 place-items-center rounded-lg text-ink-sub hover:bg-surface-muted focus-visible:outline-2 focus-visible:outline-woori-blue"><X size={20} aria-hidden="true" /></Dialog.Close>
        </div>
      </div>
      <Dialog.Description className="sr-only">행사·직접 등록한 예약·입고 예정 일정입니다. 일정 이름을 누르면 상세 내용을 볼 수 있어요.</Dialog.Description>
      <div className="min-h-0 space-y-4 overflow-y-auto">
        {adding && <HomeCalendarEventForm key={date} date={date} onDone={() => { setAdding(false); setSaved(true) }} onCancel={() => setAdding(false)} />}
        {saved && <p role="status" className="text-[11px] text-success">일정을 추가했어요. 이 로그인에서 임시 보관됩니다.</p>}
        {fetching && <p role="status" className="text-[11px] text-woori-deep">일정을 새로고침하고 있어요.</p>}
        {!fetching && feedback && <p role={failed ? 'alert' : 'status'} className={`text-[11px] ${failed ? 'text-danger' : 'text-woori-deep'}`}>{feedback}</p>}
        {notices.length > 0 && <div className="rounded-lg bg-warning-bg p-2.5 text-[11px] text-amber-800">{notices.map((notice) => <p key={notice}>{notice}</p>)}</div>}
        {CALENDAR_CATEGORIES.map((category) => {
          const items = events.filter((event) => calendarCategory(event) === category.key)
          const empty = category.key === 'RESERVATION' ? '직접 등록한 예약이 없어요.' : category.key === 'DELIVERY' ? '표시할 입고 예정이 없어요.' : emptyText
          return <section key={category.key} aria-label={`${category.label} 일정`}>
            <h3 className={`flex items-center gap-2 rounded-lg px-3 py-2 text-caption font-bold ${category.tint} ${category.text}`}><span aria-hidden="true" className={`size-2 rounded-full ${category.color}`} />{category.label}<span className="num ml-auto text-[11px] font-medium">{items.length}건</span></h3>
            {!items.length && <p className="px-3 py-3 text-[11px] text-ink-sub">{empty}</p>}
            {items.map((event) => <details key={event.id} className="group border-b border-line last:border-b-0">
              <summary className="flex min-h-11 cursor-pointer list-none items-center gap-2 px-3 py-2.5 text-caption font-medium text-ink [&::-webkit-details-marker]:hidden">
                <span className={`min-w-0 flex-1 break-words ${event.type === 'HOLIDAY' ? 'text-danger' : ''}`}>{event.mock ? '[시연] ' : ''}{event.title}</span>
                <ChevronDown size={14} aria-hidden="true" className="shrink-0 text-ink-sub transition-transform group-open:rotate-180" />
              </summary>
              <div className="space-y-1 px-3 pb-3 text-[11px] leading-relaxed text-ink-sub">
                <p>{formatCalendarDate(event.startDate)}{event.endDate !== event.startDate ? ` – ${formatCalendarDate(event.endDate)}` : ''}</p>
                {event.description && <p>{event.description}</p>}
                {event.purchaseOrderId && <Link to="/orders" className="inline-flex min-h-8 items-center font-bold text-woori-deep">발주 #{event.purchaseOrderId} 보기 ›</Link>}
              </div>
            </details>)}
          </section>
        })}
      </div>
    </Dialog.Content>
  </Dialog.Portal>
}
