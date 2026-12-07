import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { Dialog } from 'radix-ui'
import { ChevronDown, ChevronLeft, ChevronRight, Cloud, CloudRain, CloudSnow, Plus, Sun, X } from 'lucide-react'
import { useIsDesktop } from '@/hooks/useViewport'
import { useStoreWeeklyWeather } from '@/hooks/useStoreWeather'
import { getHomeEventsForDate } from '@/utils/home'
import { formatCalendarDate, todayDateKey } from '@/utils/format'
import { weatherView } from '@/utils/weather'
import { useHomeCalendar, useLocalHomeEvents } from '@/features/home/queries'
import { useCouponCalendar } from '@/features/coupon/queries'
import { couponCalendarEvents } from '@/features/coupon/couponCalendarModel'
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
  const weekStart = today
  const days = Array.from({ length: 7 }, (_, index) => shiftDay(weekStart, index))
  const selectedDate = days.includes(selected) ? selected : today
  const selectedIndex = days.indexOf(selectedDate)
  const [year, month] = weekStart.split('-').map(Number)
  const [endYear, endMonth] = days[6].split('-').map(Number)
  const query = useHomeCalendar({ year, month, radiusMeters: 1000 })
  const endQuery = useHomeCalendar({ year: endYear, month: endMonth, radiusMeters: 1000 })
  const calendarQueries = weekStart.slice(0, 7) === days[6].slice(0, 7) ? [query] : [query, endQuery]
  const weather = useStoreWeeklyWeather(today)
  const couponQuery = useCouponCalendar({ from: weekStart, to: days[6] })
  const coupons = couponCalendarEvents(couponQuery.isError ? [] : couponQuery.data ?? [], days)
  const couponIncomplete = couponQuery.isPending || couponQuery.isError || coupons.unknownSchedule
  const couponMessage = couponQuery.isError ? couponQuery.error.message
    : couponQuery.isPending ? '쿠폰 일정을 불러오고 있어요.'
      : coupons.unknownSchedule ? '일부 쿠폰의 적용 요일을 확인할 수 없어요.' : ''
  const local = useLocalHomeEvents()
  const fetching = calendarQueries.some((item) => item.isFetching)
  const failure = calendarQueries.find((item) => item.isError)
  const failed = Boolean(failure)
  const calendarData = calendarQueries.flatMap((item) => item.data ? [item.data] : [])
  const feedbackText = failed ? `일부 일정을 불러오지 못했어요. ${failure.error.message}${calendarData.length ? ' 받은 일정은 계속 표시해요.' : ''}` : ''
  const remoteEvents = [...new Map(calendarData.flatMap(calendarEvents).map((event) => [event.id, event])).values()]
  const events = filterCalendarEvents([...remoteEvents, ...(local.data ?? []), ...coupons.events], duration)
  const notices = [...new Set(calendarData.flatMap(calendarNotices))]
  const selectedQuery = selectedDate.slice(0, 7) === weekStart.slice(0, 7) ? query : endQuery
  const forecasts = new Map(!weather.isError && weather.data?.mock === false
    ? (weather.data.days ?? []).filter((day) => day.status === 'AVAILABLE').map((day) => [day.date, day]) : [])

  const openDay = (date) => {
    if (!days.includes(date)) return
    setSelected(date)
    setPopupOpen(true)
  }
  const emptyText = selectedQuery.isError ? `일정을 불러오지 못했어요. ${selectedQuery.error.message}`
    : selectedQuery.isFetching && !selectedQuery.data ? '일정을 불러오고 있어요.'
      : !selectedQuery.data ? '일정을 아직 받지 못했어요.'
        : selectedQuery.data.complete === false ? '현재 받은 일정에는 없어요. 누락된 일정이 있을 수 있어요.'
          : duration === 'ALL' ? '조회된 일정이 없어요.' : '선택한 기간 분류에 해당하는 일정이 없어요.'

  return (
    <section data-coach="home-calendar" aria-labelledby="home-calendar-title" aria-busy={fetching} className="flex min-w-0 flex-col rounded-card border border-line bg-white p-4">
      <div className="mb-4 flex flex-wrap items-center justify-between gap-2">
        <h2 id="home-calendar-title" className="text-h2 font-bold text-ink">운영 위클리 캘린더</h2>
        <span className="num text-caption text-ink-sub">{Number(weekStart.slice(5, 7))}/{Number(weekStart.slice(8))} – {Number(days[6].slice(5, 7))}/{Number(days[6].slice(8))}</span>
      </div>
      <div className="mb-4 flex flex-col gap-3">
        <div role="group" aria-label="지역 행사 기간 분류" className="segmented-control grid grid-cols-4 bg-surface-muted">
          {[['ALL', { label: '전체' }], ...Object.entries(EVENT_DURATIONS)].map(([key, value]) => <button key={key} type="button" aria-pressed={duration === key} title={value.description} onClick={() => setDuration(key)} className={`min-h-8 rounded-lg px-2 text-caption transition-colors focus-visible:outline-2 focus-visible:outline-woori-blue ${duration === key ? 'bg-white font-bold text-ink shadow-sm' : 'text-ink-sub'}`}>{value.label}</button>)}
        </div>
        <ul aria-label="일정 색상" className="flex flex-wrap items-center justify-between gap-x-3 gap-y-2 px-1 text-caption text-ink-sub">
          {CALENDAR_CATEGORIES.map((category) => <li key={category.key} className="inline-flex items-center gap-1.5"><span aria-hidden="true" className={`size-2 rounded-full ${category.color}`} />{category.label}</li>)}
        </ul>
      </div>
      {fetching && <p role="status" className="sr-only">일정을 불러오고 있어요.</p>}
      {!fetching && feedbackText && <p role={failed ? 'alert' : 'status'} className={`mb-2 rounded-input p-3 text-caption ${failed ? 'bg-danger-bg text-danger' : 'bg-woori-tint text-woori-deep'}`}>{feedbackText}</p>}
      {notices.length > 0 && <ul className="mb-2 rounded-input bg-warning-bg p-3 text-caption text-amber-800">{notices.map((notice) => <li key={notice}>{notice}</li>)}</ul>}
      <div role="group" aria-label={`${formatCalendarDate(weekStart)}부터 ${formatCalendarDate(days[6])}까지 주간 일정`} className="grid grid-cols-7 gap-1">
        {days.map((date) => {
          const dayEvents = getHomeEventsForDate(events, date)
          const dayQuery = date.slice(0, 7) === weekStart.slice(0, 7) ? query : endQuery
          const weekday = new Date(`${date}T00:00:00Z`).getUTCDay()
          const active = date === selectedDate
          const weatherDay = forecasts.get(date)
          const forecast = weatherView(weatherDay?.forecast)
          const [WeatherIcon, weatherColor] = WEATHER_ICONS[forecast?.kind] ?? WEATHER_ICONS.cloud
          const period = weatherDay?.source === 'KMA_MID_TERM' ? `${weatherDay.regionName} 광역·오후 예보` : `${forecast?.at ?? ''} 예보`
          const forecastTitle = forecast ? `기상청 ${period} · ${forecast.label}${forecast.temp !== '—' ? ` ${forecast.temp}` : ''}${forecast.rain !== null ? ` · 강수확률 ${forecast.rain}%` : ''}` : '날씨 예보 미확보'
          const titles = dayEvents.map((event) => event.title).join(' · ')
          const incomplete = !dayQuery.data || dayQuery.isError || dayQuery.data.complete === false || couponIncomplete
          const countLabel = dayEvents.length ? `${dayEvents.length}${incomplete ? '+' : ''}` : incomplete ? '—' : '0'
          return <button key={date} type="button" aria-current={date === today ? 'date' : undefined} aria-pressed={active} aria-label={`${date.replaceAll('-', ' ')}, ${titles || (incomplete ? '일정 확인 중' : '확인된 일정 없음')}, ${forecastTitle}`} onClick={() => openDay(date)} className={`flex min-h-[112px] min-w-0 flex-col items-center gap-2 rounded-[14px] px-0.5 py-3 transition-colors focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-woori-blue ${active ? 'bg-woori-tint' : 'bg-white hover:bg-surface-muted'}`}>
            <span className={`text-[11px] font-medium ${active ? 'text-woori-deep' : weekday === 0 ? 'text-danger' : weekday === 6 ? 'text-woori-deep' : 'text-ink-sub'}`}>{date === today ? '오늘' : WEEKDAYS[weekday]}</span>
            <span className="flex items-center justify-center gap-0.5">
              <span className={`num text-[17px] leading-5 font-bold ${active ? 'text-woori-deep' : dayEvents.some((event) => event.type === 'HOLIDAY') ? 'text-danger' : 'text-ink'}`}>{Number(date.slice(8))}</span>
              {forecast ? <span role="img" aria-label={forecastTitle} title={forecastTitle}><WeatherIcon size={12} aria-hidden="true" className={weatherColor} /></span> : <span title={forecastTitle} aria-label={forecastTitle} className="text-[10px] text-ink-mute">—</span>}
            </span>
            <span className="mt-auto flex h-2 items-center justify-center gap-0.5" aria-hidden="true">
              {CALENDAR_CATEGORIES.filter((category) => dayEvents.some((event) => calendarCategory(event) === category.key)).map((category) => <span key={category.key} className={`size-1.5 rounded-full ${category.color}`} />)}
            </span>
            <span className={`num text-[11px] font-medium ${active ? 'text-woori-deep' : 'text-ink-sub'}`}>{countLabel}{countLabel !== '—' && '건'}</span>
          </button>
        })}
      </div>
      <div className="mt-2 flex flex-wrap items-center gap-x-2 text-[11px] text-ink-sub">
        {weather.isPending ? <span role="status">날씨 조회 중…</span>
          : weather.isError ? <><span>날씨: {weather.error.message}</span><button type="button" onClick={() => weather.refetch()} className="min-h-8 font-bold text-woori-deep">날씨 다시 조회</button></>
            : weather.data?.mock === false && weather.data?.status === 'COMPLETE' ? null
              : weather.data?.mock === false ? <span role="status">{weather.data.notices?.join(' ') || '일부 날짜의 예보를 아직 받지 못했어요.'}</span>
              : <span>실제 날씨 예보를 아직 받지 못했어요.{weather.data?.mock ? ' 현재 날씨 API는 시연 모드예요.' : ''}</span>}
      </div>
      <Dialog.Root open={popupOpen} onOpenChange={setPopupOpen}>
        <DayPopup key={popupOpen ? selectedDate : 'closed'} date={selectedDate} previousDate={days[selectedIndex - 1]} nextDate={days[selectedIndex + 1]} onDateChange={openDay} events={getHomeEventsForDate(events, selectedDate)} emptyText={emptyText} notices={notices} fetching={fetching} feedback={feedbackText} failed={failed} couponIncomplete={couponIncomplete} couponMessage={couponMessage} couponFailed={couponQuery.isError} />
      </Dialog.Root>
    </section>
  )
}

function DayPopup({ date, previousDate, nextDate, onDateChange, events, emptyText, notices, fetching, feedback, failed, couponIncomplete, couponMessage, couponFailed }) {
  const desktop = useIsDesktop()
  const [adding, setAdding] = useState(false)
  const [saved, setSaved] = useState(false)
  return <Dialog.Portal>
    <Dialog.Overlay className="fixed inset-0 z-[60] bg-black/45" />
    <Dialog.Content className={`fixed z-[60] flex h-[85dvh] max-h-[85dvh] flex-col overflow-hidden bg-white p-4 shadow-xl md:p-5 ${desktop ? 'top-1/2 left-1/2 w-[520px] -translate-x-1/2 -translate-y-1/2 rounded-card' : 'inset-x-0 bottom-0 rounded-t-[20px] pb-8'}`}>
      <div className="mb-4 flex shrink-0 items-center gap-2 border-b border-line pb-3">
        <div className="grid shrink-0 grid-cols-[32px_auto_32px] items-center gap-1">
          {previousDate ? <button type="button" onClick={() => onDateChange(previousDate)} aria-label={`${formatCalendarDate(previousDate)}로 이동`} className="grid size-8 place-items-center rounded-lg text-ink-sub hover:bg-surface-muted focus-visible:outline-2 focus-visible:outline-woori-blue"><ChevronLeft size={18} aria-hidden="true" /></button> : <span aria-hidden="true" />}
          <Dialog.Title className="text-center text-h2 font-bold whitespace-nowrap text-ink">{formatCalendarDate(date)}</Dialog.Title>
          {nextDate ? <button type="button" onClick={() => onDateChange(nextDate)} aria-label={`${formatCalendarDate(nextDate)}로 이동`} className="grid size-8 place-items-center rounded-lg text-ink-sub hover:bg-surface-muted focus-visible:outline-2 focus-visible:outline-woori-blue"><ChevronRight size={18} aria-hidden="true" /></button> : <span aria-hidden="true" />}
        </div>
        <div className="ml-auto flex items-center gap-1">
          {!adding && <button type="button" onClick={() => { setAdding(true); setSaved(false) }} aria-expanded={adding} className="inline-flex min-h-8 items-center gap-1 rounded-lg bg-woori-tint px-2 text-[12px] font-bold text-woori-deep hover:bg-woori-blue/10"><Plus size={12} aria-hidden="true" />일정 추가</button>}
          <Dialog.Close aria-label="닫기" className="grid size-9 shrink-0 place-items-center rounded-lg text-ink-sub hover:bg-surface-muted focus-visible:outline-2 focus-visible:outline-woori-blue"><X size={20} aria-hidden="true" /></Dialog.Close>
        </div>
      </div>
      <Dialog.Description className="sr-only">날짜별 일정입니다. 일정 이름을 누르면 상세 내용을 볼 수 있어요.</Dialog.Description>
      {adding ? <div className="min-h-0 flex-1 overflow-hidden"><HomeCalendarEventForm key={date} date={date} onDone={() => { setAdding(false); setSaved(true) }} onCancel={() => setAdding(false)} /></div> : <div className="min-h-0 flex-1 space-y-5 overflow-y-auto overscroll-contain">
        {saved && <p role="status" className="text-[11px] text-success">일정을 추가했어요. 이 로그인에서 임시 보관됩니다.</p>}
        {fetching && <p role="status" className="text-[11px] text-woori-deep">일정을 불러오고 있어요.</p>}
        {!fetching && feedback && <p role={failed ? 'alert' : 'status'} className={`text-[11px] ${failed ? 'text-danger' : 'text-woori-deep'}`}>{feedback}</p>}
        {notices.length > 0 && <div className="rounded-lg bg-warning-bg p-2.5 text-[11px] text-amber-800">{notices.map((notice) => <p key={notice}>{notice}</p>)}</div>}
        {CALENDAR_CATEGORIES.map((category) => {
          const items = events.filter((event) => calendarCategory(event) === category.key)
          const isCoupon = category.key === 'COUPON'
          const count = isCoupon && couponIncomplete ? items.length ? `${items.length}건 이상` : '—' : `${items.length}건`
          const empty = category.key === 'RESERVATION' ? '직접 등록한 예약이 없어요.' : category.key === 'DELIVERY' ? '표시할 입고 예정이 없어요.' : isCoupon ? '등록된 쿠폰 일정이 없어요.' : emptyText
          return <section key={category.key} aria-label={`${category.label} 일정`}>
            <h3 className={`flex items-center gap-2 rounded-input px-3 py-2.5 text-label font-bold ${category.tint} ${category.text}`}><span aria-hidden="true" className={`size-2 rounded-full ${category.color}`} />{category.label}<span className="num ml-auto text-[11px] font-medium">{count}</span></h3>
            {isCoupon && couponMessage && <p role={couponFailed ? 'alert' : 'status'} className={`px-3 py-3 text-[11px] ${couponFailed ? 'text-danger' : 'text-ink-sub'}`}>{couponMessage}</p>}
            {!items.length && !(isCoupon && couponMessage) && <p className="px-3 py-3 text-[11px] text-ink-sub">{empty}</p>}
            {items.map((event) => <details key={event.id} className="group border-b border-line last:border-b-0">
              <summary className="flex min-h-11 cursor-pointer list-none items-center gap-2 px-3 py-3 text-label font-medium text-ink [&::-webkit-details-marker]:hidden">
                <span className={`min-w-0 flex-1 break-words ${event.type === 'HOLIDAY' ? 'text-danger' : ''}`}>{event.mock ? '[시연] ' : ''}{event.title}</span>
                <ChevronDown size={14} aria-hidden="true" className="shrink-0 text-ink-sub transition-transform group-open:rotate-180" />
              </summary>
              <div className="space-y-1 px-3 pb-3 text-[11px] leading-relaxed text-ink-sub">
                <p>{formatCalendarDate(event.periodStartDate ?? event.startDate)}{(event.periodEndDate ?? event.endDate) !== (event.periodStartDate ?? event.startDate) ? ` – ${formatCalendarDate(event.periodEndDate ?? event.endDate)}` : ''}</p>
                {event.description && <p>{event.description}</p>}
                {event.purchaseOrderId && <Link to="/orders" className="inline-flex min-h-8 items-center font-bold text-woori-deep">발주 #{event.purchaseOrderId} 보기 ›</Link>}
                {event.couponId && <Link to="/benefits/performance" className="inline-flex min-h-8 items-center font-bold text-woori-deep">쿠폰 관리 보기 ›</Link>}
              </div>
            </details>)}
          </section>
        })}
      </div>}
    </Dialog.Content>
  </Dialog.Portal>
}
