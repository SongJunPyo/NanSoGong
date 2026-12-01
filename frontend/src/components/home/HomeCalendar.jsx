import { useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { Dialog } from 'radix-ui'
import { ChevronLeft, ChevronRight, LoaderCircle, Plus, RefreshCw, X } from 'lucide-react'
import { useIsDesktop } from '@/hooks/useViewport'
import { getCalendarDays, getHomeEventsForDate, shiftCalendarMonth } from '@/utils/home'
import { formatCalendarDate, formatCalendarMonth, todayDateKey } from '@/utils/format'
import { useHomeCalendar, useHomeStore, useLocalHomeEvents } from '@/features/home/queries'
import { calendarEvents, calendarNotices, HOME_CALENDAR_TYPES, HOME_SOURCES, homeTimestamp } from '@/features/home/homeModel'
import { calendarDaySummary, calendarRequestKey, EVENT_DURATIONS, eventDuration, filterCalendarEvents } from '@/features/home/calendarModel'
import HomeCalendarEventForm from './HomeCalendarEventForm'

const WEEKDAYS = ['일', '월', '화', '수', '목', '금', '토']
const shiftDay = (key, offset) => {
  const date = new Date(`${key}T00:00:00Z`)
  date.setUTCDate(date.getUTCDate() + offset)
  return date.toISOString().slice(0, 10)
}

/** 달·반경 선택과 서버 조회를 분리한다. 날짜 팝업의 직접 일정은 기존처럼 임시 보관한다. */
export default function HomeCalendar() {
  const today = todayDateKey()
  const [month, setMonth] = useState(() => `${today.slice(0, 7)}-01`)
  const [radiusMeters, setRadiusMeters] = useState(1000)
  const [duration, setDuration] = useState('ALL')
  const [selected, setSelected] = useState(today)
  const [popupOpen, setPopupOpen] = useState(false)
  const [requestedFor, setRequestedFor] = useState(null)
  const [feedback, setFeedback] = useState('')
  const requestSequence = useRef(0)
  const [year, monthNumber] = month.split('-').map(Number)
  const params = { year, month: monthNumber, radiusMeters }
  const requestKey = calendarRequestKey(params)
  const query = useHomeCalendar(params)
  const local = useLocalHomeEvents()
  const store = useHomeStore()
  const requested = requestedFor === requestKey
  const fetching = requested && query.isFetching
  const failed = requested && query.isError
  const data = requested && !failed ? query.data : null
  const remoteEvents = calendarEvents(data)
  const events = filterCalendarEvents([...remoteEvents, ...(local.data ?? [])], duration)
  const notices = calendarNotices(data)

  const resetRequest = () => {
    requestSequence.current += 1
    setRequestedFor(null)
    setFeedback('')
  }
  const changeMonth = (next) => {
    if (next !== month) { resetRequest(); setMonth(next) }
  }
  const moveDay = (date) => {
    setSelected(date)
    changeMonth(`${date.slice(0, 7)}-01`)
  }
  const moveMonth = (offset) => {
    const next = shiftCalendarMonth(month, offset)
    changeMonth(next)
    setSelected(next)
  }
  const refresh = async () => {
    if (query.isFetching) return
    const sequence = ++requestSequence.current
    setRequestedFor(requestKey)
    setFeedback('')
    const result = await query.refetch()
    if (sequence !== requestSequence.current) return
    setFeedback(result.isError ? `새로고침하지 못했어요. ${result.error.message}`
      : result.data.complete ? '새로고침 완료 · 선택한 달의 일정을 불러왔어요.' : '새로고침 완료 · 일부 출처는 확인하지 못했어요.')
  }
  const emptyText = fetching ? '일정을 새로고침하고 있어요.'
    : !requested ? '공공 일정을 확인하려면 새로고침을 눌러 주세요.'
      : failed ? query.error.message
        : data?.complete === false ? '현재 받은 일정에는 없어요. 누락된 일정이 있을 수 있어요.'
          : duration === 'ALL' ? '조회된 일정이 없어요.' : '선택한 기간 분류에 해당하는 일정이 없어요.'
  const showToday = () => { moveDay(today); setPopupOpen(true) }
  const todayEvents = getHomeEventsForDate(events, today)

  return (
    <section data-coach="home-calendar" aria-labelledby="home-calendar-title" aria-busy={fetching} className="flex min-w-0 flex-col rounded-card border border-line bg-white p-3 md:p-4">
      <div className="flex flex-wrap items-center gap-2">
        <h2 id="home-calendar-title" className="mr-auto text-h2 font-bold text-ink">운영 캘린더</h2>
        <button type="button" disabled={fetching} onClick={refresh} className="inline-flex min-h-11 items-center gap-1.5 px-2 text-label font-bold text-woori-deep disabled:opacity-60">
          <RefreshCw size={15} aria-hidden="true" className={fetching ? 'animate-spin' : ''} />{fetching ? '새로고침 중' : '새로고침'}
        </button>
      </div>
      <p className="mb-2 text-caption text-ink-sub">달과 반경을 선택한 뒤 오른쪽 위 <strong>새로고침</strong>을 눌러 일정을 확인해 주세요.</p>
      <div className="mb-2 flex flex-wrap gap-x-3 gap-y-1 text-caption text-ink-sub">
        {Object.entries(HOME_CALENDAR_TYPES).map(([key, type]) => <span key={key} className="inline-flex items-center gap-1"><span aria-hidden="true" className={`size-2 rounded-full ${type.dot}`} />{type.label}</span>)}
      </div>
      <div className="mb-2 flex flex-wrap items-center gap-2 text-caption text-ink-sub">
        <label htmlFor="home-event-radius">주변 행사 반경</label>
        <select id="home-event-radius" value={radiusMeters} onChange={(event) => { resetRequest(); setRadiusMeters(Number(event.target.value)) }} className="min-h-11 rounded-input border border-line bg-white px-2 text-label text-ink">
          <option value={500}>500m</option><option value={1000}>1km</option><option value={3000}>3km</option>
        </select>
        <span className="min-w-0 break-words">{store.data?.address ? `기준: ${store.data.address}` : '저장된 매장 주소 기준'}</span>
      </div>
      <div role="group" aria-label="지역 행사 기간 분류" className="mb-2 flex flex-wrap gap-1">
        {[['ALL', { label: '전체' }], ...Object.entries(EVENT_DURATIONS)].map(([key, value]) => <button key={key} type="button" aria-pressed={duration === key} title={value.description} onClick={() => setDuration(key)} className={`min-h-10 rounded-chip px-3 text-caption ${duration === key ? 'bg-woori-deep font-bold text-white' : 'bg-surface-muted text-ink-sub'}`}>{value.label}</button>)}
        <p className="mt-1 w-full text-[11px] text-ink-sub">지역 행사만 분류해요 · 당일 1일 / 단기 2~7일 / 장기 8일 이상</p>
      </div>
      <div className="mb-2 grid grid-cols-[1fr_auto_1fr] items-center gap-1">
        <button type="button" aria-label="이전 달" onClick={() => moveMonth(-1)} className="flex size-11 items-center justify-center rounded-lg hover:bg-surface-muted"><ChevronLeft size={18} /></button>
        <h3 aria-live="polite" className="text-label font-bold text-ink">{formatCalendarMonth(month)}</h3>
        <div className="flex justify-end"><button type="button" onClick={() => moveDay(today)} className="min-h-11 px-2 text-caption font-bold text-woori-deep">오늘</button><button type="button" aria-label="다음 달" onClick={() => moveMonth(1)} className="flex size-11 items-center justify-center rounded-lg hover:bg-surface-muted"><ChevronRight size={18} /></button></div>
      </div>
      {fetching && <p role="status" className="mb-2 flex items-center gap-2 rounded-input bg-woori-tint p-3 text-label font-medium text-woori-deep"><LoaderCircle size={18} className="shrink-0 animate-spin" />일정을 새로고침하고 있어요.</p>}
      {!fetching && feedback && <p role={failed ? 'alert' : 'status'} className={`mb-2 rounded-input p-3 text-caption ${failed ? 'bg-danger-bg text-danger' : 'bg-woori-tint text-woori-deep'}`}>{feedback}</p>}
      {!requested && <p className="mb-2 text-caption text-ink-sub">이 달의 공공 일정은 아직 조회하지 않았어요. 직접 등록한 일정은 계속 볼 수 있어요.</p>}
      {notices.length > 0 && <ul className="mb-2 rounded-input bg-warning-bg p-3 text-caption text-amber-800">{notices.map((notice) => <li key={notice}>{notice}</li>)}</ul>}
      <div className="grid grid-cols-7" aria-hidden="true">{WEEKDAYS.map((day, index) => <span key={day} className={`pb-1 text-center text-caption ${index === 0 ? 'text-danger' : 'text-ink-sub'}`}>{day}</span>)}</div>
      <div role="group" aria-label={formatCalendarMonth(month)} className="grid grid-cols-7 gap-0.5">
        {getCalendarDays(month).map((date) => {
          const inMonth = date.slice(0, 7) === month.slice(0, 7)
          const dayEvents = inMonth ? getHomeEventsForDate(events, date) : []
          const summary = calendarDaySummary(dayEvents)
          const holiday = summary.holidays.length > 0
          const hint = summary.holidays.map((event) => event.title).join(' · ')
          return <button key={date} type="button" disabled={!inMonth} aria-current={date === today ? 'date' : undefined} aria-label={`${date.replaceAll('-', ' ')}, ${hint ? `${hint}, ` : ''}${requested ? `받은 일정 ${dayEvents.length}건` : '공공 일정 조회 전'}`} onClick={() => { setSelected(date); setPopupOpen(true) }} className={`flex min-h-16 min-w-0 flex-col items-center gap-0.5 rounded-lg py-1 text-[13px] hover:bg-surface-muted focus-visible:outline-2 focus-visible:outline-woori-blue md:min-h-20 ${date === today ? 'bg-woori-tint ring-1 ring-inset ring-woori-blue' : ''} ${!inMonth ? 'text-ink-mute/50' : holiday ? 'font-bold text-danger' : 'text-ink'}`}>
            {Number(date.slice(8))}
            {holiday && <span className="w-full truncate px-0.5 text-[10px] font-bold text-danger" title={hint}>{hint}</span>}
            {summary.eventCount > 0 && <span className="text-[10px] text-amber-800">행사 {summary.eventCount}</span>}
            {summary.deliveryCount > 0 && <span className="text-[10px] text-woori-deep">입고 {summary.deliveryCount}</span>}
            {summary.custom.length > 0 && <span className="text-[10px] text-success">직접 등록 {summary.custom.length}</span>}
          </button>
        })}
      </div>
      <button type="button" onClick={showToday} className="mt-3 flex min-h-12 items-center gap-2 border-t border-line px-1 pt-2 text-label font-bold text-ink">
        오늘 일정 보기{requested && month.slice(0, 7) === today.slice(0, 7) ? ` · 확인된 ${todayEvents.length}건` : ''}<ChevronRight size={17} className="ml-auto text-woori-deep" />
      </button>
      {data && <details className="mt-2 text-[11px] text-ink-sub"><summary className="cursor-pointer py-2">조회 출처·기준 시각</summary>{data.sources.filter((source) => source.available).map((source) => <p key={source.source}>{HOME_SOURCES[source.source] ?? source.source} · {source.mock ? '시연 · ' : ''}{homeTimestamp(source.fetchedAt)}</p>)}</details>}
      <Dialog.Root open={popupOpen} onOpenChange={setPopupOpen}>
        <DayPopup key={popupOpen ? selected : 'closed'} date={selected} events={getHomeEventsForDate(events, selected)} emptyText={emptyText} notices={notices} onMove={moveDay} onRefresh={refresh} fetching={fetching} feedback={feedback} failed={failed} />
      </Dialog.Root>
    </section>
  )
}

function DayPopup({ date, events, emptyText, notices, onMove, onRefresh, fetching, feedback, failed }) {
  const desktop = useIsDesktop()
  const [adding, setAdding] = useState(false)
  const [saved, setSaved] = useState(false)
  const groups = [
    { key: 'HOLIDAY', label: '공휴일', events: events.filter((event) => event.type === 'HOLIDAY') },
    { key: 'CUSTOM', label: '직접 등록', events: events.filter((event) => event.type === 'CUSTOM') },
    { key: 'DELIVERY', label: '입고 예정', events: events.filter((event) => event.type === 'DELIVERY') },
    ...Object.entries(EVENT_DURATIONS).map(([key, type]) => ({ key, label: `${type.label} 행사 · ${type.description}`, events: events.filter((event) => event.type === 'EVENT' && eventDuration(event) === key) })),
  ].filter((group) => group.events.length)
  const move = (next) => { setAdding(false); setSaved(false); onMove(next) }
  return <Dialog.Portal>
    <Dialog.Overlay className="fixed inset-0 z-[60] bg-black/45" />
    <Dialog.Content className={`fixed z-[60] flex max-h-[85dvh] flex-col bg-white p-4 shadow-xl md:p-5 ${desktop ? 'top-1/2 left-1/2 w-[560px] -translate-x-1/2 -translate-y-1/2 rounded-card' : 'inset-x-0 bottom-0 rounded-t-[20px] pb-8'}`}>
      <div className="flex items-center gap-1">
        <button type="button" aria-label="전날" onClick={() => move(shiftDay(date, -1))} className="flex size-11 items-center justify-center"><ChevronLeft size={18} /></button>
        <Dialog.Title className="text-h2 font-bold text-ink">{formatCalendarDate(date)}</Dialog.Title>
        <button type="button" aria-label="다음 날" onClick={() => move(shiftDay(date, 1))} className="flex size-11 items-center justify-center"><ChevronRight size={18} /></button>
        <Dialog.Close aria-label="닫기" className="ml-auto flex size-11 items-center justify-center"><X size={20} /></Dialog.Close>
      </div>
      <Dialog.Description className="mb-2 text-caption text-ink-sub">공휴일·입고 예정·직접 일정과 기간별 주변 행사를 확인해요.</Dialog.Description>
      <div className="mb-2 flex flex-wrap gap-2">
        <button type="button" onClick={() => { setAdding((value) => !value); setSaved(false) }} className="inline-flex min-h-11 items-center gap-1 rounded-input bg-woori-deep px-3 text-label font-bold text-white"><Plus size={16} />일정 추가</button>
        <button type="button" onClick={onRefresh} disabled={fetching} className="min-h-11 px-3 text-label font-bold text-woori-deep disabled:opacity-50">{fetching ? '새로고침 중' : '새로고침'}</button>
      </div>
      <div className="min-h-0 overflow-y-auto">
        {adding && <HomeCalendarEventForm key={date} date={date} onDone={() => { setAdding(false); setSaved(true) }} onCancel={() => setAdding(false)} />}
        {saved && <p role="status" className="mb-2 text-caption text-success">일정을 추가했어요. 이 로그인에서 임시 보관됩니다.</p>}
        {fetching && <p role="status" className="mb-2 text-label text-woori-deep">일정을 새로고침하고 있어요.</p>}
        {!fetching && feedback && <p role={failed ? 'alert' : 'status'} className={`mb-2 text-caption ${failed ? 'text-danger' : 'text-woori-deep'}`}>{feedback}</p>}
        {notices.map((notice) => <p key={notice} className="mb-2 text-caption text-amber-800">{notice}</p>)}
        {!events.length && !adding && <p className="py-6 text-label text-ink-sub">{emptyText}</p>}
        {groups.map((group) => <details key={group.key} open={group.key !== 'LONG'} className="mb-2 rounded-input border border-line px-3">
          <summary className="cursor-pointer py-3 text-label font-bold text-ink">{group.label} <span className="text-ink-sub">{group.events.length}건</span></summary>
          {group.events.map((event) => <div key={event.id} className="border-t border-line py-3">
            <p className={`font-bold ${event.type === 'HOLIDAY' ? 'text-danger' : 'text-ink'}`}>{event.mock ? '[시연] ' : ''}{event.title}{event.purchaseOrderId ? ` · #${event.purchaseOrderId}` : ''}</p>
            <p className="mt-1 text-caption text-ink-sub">{formatCalendarDate(event.startDate)}{event.endDate !== event.startDate ? ` – ${formatCalendarDate(event.endDate)}` : ''}</p>
            <p className="mt-1 text-caption text-ink-sub">{event.description}</p>
            {event.purchaseOrderId && <Link to="/orders" className="inline-flex min-h-11 items-center text-label font-bold text-woori-deep">발주 목록 보기 ›</Link>}
          </div>)}
        </details>)}
      </div>
    </Dialog.Content>
  </Dialog.Portal>
}
