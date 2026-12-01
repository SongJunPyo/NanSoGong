import { useState } from 'react'
import { Link } from 'react-router-dom'
import { Dialog } from 'radix-ui'
import { ChevronLeft, ChevronRight, X } from 'lucide-react'
import { useIsDesktop } from '@/hooks/useViewport'
import { getCalendarDays, getHomeEventsForDate, shiftCalendarMonth } from '@/utils/home'
import { formatCalendarDate, formatCalendarMonth, todayDateKey } from '@/utils/format'
import { useHomeCalendar } from '@/features/home/queries'
import { calendarEvents, calendarNotices, HOME_CALENDAR_TYPES, HOME_SOURCES, homeTimestamp } from '@/features/home/homeModel'
import { HomePagination } from './HomeBriefing'
import { Skeleton } from '@/components/ui/loading'

const WEEKDAYS = ['일', '월', '화', '수', '목', '금', '토']
const shiftDay = (key, offset) => {
  const date = new Date(`${key}T00:00:00Z`)
  date.setUTCDate(date.getUTCDate() + offset)
  return date.toISOString().slice(0, 10)
}
const eventType = (type) => HOME_CALENDAR_TYPES[type] ?? { label: '일정', dot: 'bg-ink-mute' }

/** 월별 공휴일·주변 행사·입고 예정. 직접 일정 등록은 서버 기능이 생길 때 연결한다. */
export default function HomeCalendar() {
  const today = todayDateKey()
  const [month, setMonth] = useState(() => `${today.slice(0, 7)}-01`)
  const [selected, setSelected] = useState(today)
  const [popupOpen, setPopupOpen] = useState(false)
  const [page, setPage] = useState(0)
  const [year, monthNumber] = month.split('-').map(Number)
  const query = useHomeCalendar({ year, month: monthNumber, radiusMeters: 3000, page, size: 100 })
  const data = query.isError ? null : query.data
  const events = calendarEvents(data)
  const notices = calendarNotices(data)
  const isPartial = data?.complete === false || data?.entries.totalPages > 1
  const changeMonth = (next) => { setMonth(next); setPage(0) }
  const moveDay = (date) => {
    setSelected(date)
    if (date.slice(0, 7) !== month.slice(0, 7)) changeMonth(`${date.slice(0, 7)}-01`)
  }
  const moveMonth = (offset) => { const next = shiftCalendarMonth(month, offset); changeMonth(next); setSelected(next) }
  const emptyText = query.isPending ? '일정을 불러오는 중이에요.' : query.isError ? '일정을 확인하지 못했어요.' : isPartial ? '현재 받은 일정에는 없어요. 누락된 일정이 있을 수 있어요.' : '조회된 일정이 없어요.'
  const todayEvents = month.slice(0, 7) === today.slice(0, 7) ? getHomeEventsForDate(events, today) : []

  return <section data-coach="home-calendar" aria-labelledby="home-calendar-title" className="flex min-w-0 flex-col rounded-card border border-line bg-white p-3 md:p-4">
    <div className="flex flex-wrap items-center gap-2">
      <h2 id="home-calendar-title" className="mr-auto text-h2 font-bold text-ink">운영 캘린더</h2>
      <button type="button" disabled={query.isFetching} onClick={() => query.refetch()} className="min-h-11 px-2 text-label font-bold text-woori-deep disabled:opacity-50">새로고침</button>
    </div>
    <div className="mb-2 flex flex-wrap gap-3 text-caption text-ink-sub">{Object.entries(HOME_CALENDAR_TYPES).map(([key, type]) => <span key={key} className="inline-flex items-center gap-1"><span aria-hidden="true" className={`size-2 rounded-full ${type.dot}`} />{type.label}</span>)}</div>
    <p className="mb-2 text-caption text-ink-sub">주변 행사는 매장 기준 반경 3km예요. 공휴일이 매장 휴무를 뜻하지는 않아요.</p>
    <div className="mb-2 grid grid-cols-[1fr_auto_1fr] items-center gap-1">
      <button type="button" aria-label="이전 달" onClick={() => moveMonth(-1)} className="flex size-11 items-center justify-center rounded-lg hover:bg-surface-muted"><ChevronLeft size={18} /></button>
      <h3 aria-live="polite" className="text-label font-bold text-ink">{formatCalendarMonth(month)}</h3>
      <div className="flex justify-end"><button type="button" onClick={() => { changeMonth(`${today.slice(0, 7)}-01`); setSelected(today) }} className="min-h-11 px-2 text-caption font-bold text-woori-deep">오늘</button><button type="button" aria-label="다음 달" onClick={() => moveMonth(1)} className="flex size-11 items-center justify-center rounded-lg hover:bg-surface-muted"><ChevronRight size={18} /></button></div>
    </div>
    {query.isError && <p role="alert" className="mb-2 text-label text-danger">{query.error.message}</p>}
    {notices.length > 0 && <ul role="status" className="mb-2 rounded-input bg-warning-bg p-3 text-caption text-amber-800">{notices.map((notice) => <li key={notice}>{notice}</li>)}</ul>}
    {data?.entries.totalPages > 1 && <p className="mb-2 text-caption text-ink-sub">일정 {data.entries.totalElements}건 중 현재 페이지 일정만 표시해요. 다른 페이지도 확인해 주세요.</p>}
    <div className="grid grid-cols-7" aria-hidden="true">{WEEKDAYS.map((day, index) => <span key={day} className={`pb-1 text-center text-caption ${index === 0 ? 'text-danger' : 'text-ink-sub'}`}>{day}</span>)}</div>
    <div role="group" aria-label={formatCalendarMonth(month)} aria-busy={query.isFetching} className="grid grid-cols-7 gap-0.5">
      {getCalendarDays(month).map((date) => {
        const inMonth = date.slice(0, 7) === month.slice(0, 7)
        const dayEvents = getHomeEventsForDate(events, date)
        return <button key={date} type="button" disabled={!inMonth} aria-current={date === today ? 'date' : undefined} aria-label={`${date.replaceAll('-', ' ')}, ${query.isPending ? '일정 확인 중' : query.isError ? '일정 확인 불가' : `받은 일정 ${dayEvents.length}건`}`} onClick={() => { setSelected(date); setPopupOpen(true) }} className={`flex min-h-12 min-w-0 flex-col items-center gap-0.5 rounded-lg py-1 text-[13px] hover:bg-surface-muted focus-visible:outline-2 focus-visible:outline-woori-blue md:min-h-16 ${date === today ? 'bg-woori-tint font-bold text-woori-deep ring-1 ring-inset ring-woori-blue' : inMonth ? 'text-ink' : 'text-ink-mute/50'}`}>
          {Number(date.slice(8))}<span aria-hidden="true" className="flex gap-0.5">{[...new Set(dayEvents.map((event) => event.type))].map((type) => <span key={type} className={`size-1.5 rounded-full ${eventType(type).dot}`} />)}</span>
          <span aria-hidden="true" className="hidden w-full min-w-0 px-0.5 text-[10px] text-ink-sub md:block">{dayEvents.slice(0, 1).map((event) => <span key={event.id} className="block truncate">{event.mock ? '[시연] ' : ''}{event.title}</span>)}</span>
        </button>
      })}
    </div>
    {query.isPending && <div role="status" aria-label="캘린더를 불러오는 중이에요" className="mt-2"><Skeleton className="h-4 w-3/5" /></div>}
    <HomePagination label="캘린더" page={data?.entries} onPage={setPage} />
    <div aria-label="오늘 일정" className="mt-3 border-t border-line pt-3 text-caption text-ink-sub">
      <p className="mb-1 font-bold text-ink">{month.slice(0, 7) === today.slice(0, 7) ? '오늘 일정' : '날짜를 누르면 받은 일정을 볼 수 있어요.'}</p>
      {todayEvents.map((event) => <p key={event.id}>{event.mock ? '[시연] ' : ''}{event.title}{event.purchaseOrderId ? ` · #${event.purchaseOrderId}` : ''}</p>)}
      {month.slice(0, 7) === today.slice(0, 7) && !todayEvents.length && <p>{emptyText}</p>}
    </div>
    {data && <div className="mt-2 text-[11px] text-ink-sub">{data.sources.filter((source) => source.available).map((source) => <p key={source.source}>{HOME_SOURCES[source.source] ?? source.source} · {source.mock ? '시연 · ' : ''}{homeTimestamp(source.fetchedAt)}</p>)}</div>}
    <p className="mt-3 text-caption text-ink-sub">직접 일정 등록은 준비 중이에요.</p>
    <Dialog.Root open={popupOpen} onOpenChange={setPopupOpen}>
      <DayPopup date={selected} events={getHomeEventsForDate(events, selected)} emptyText={emptyText} notices={notices} onMove={moveDay} />
    </Dialog.Root>
  </section>
}

function DayPopup({ date, events, emptyText, notices, onMove }) {
  const desktop = useIsDesktop()
  return <Dialog.Portal>
    <Dialog.Overlay className="fixed inset-0 z-[60] bg-black/45" />
    <Dialog.Content className={`fixed z-[60] flex max-h-[80dvh] flex-col bg-white p-5 shadow-xl ${desktop ? 'top-1/2 left-1/2 w-[520px] -translate-x-1/2 -translate-y-1/2 rounded-card' : 'inset-x-0 bottom-0 rounded-t-[20px] pb-8'}`}>
      <div className="flex items-center gap-2">
        <button type="button" aria-label="전날" onClick={() => onMove(shiftDay(date, -1))} className="flex size-11 items-center justify-center"><ChevronLeft size={18} /></button>
        <Dialog.Title className="text-h2 font-bold text-ink">{formatCalendarDate(date)}</Dialog.Title>
        <button type="button" aria-label="다음 날" onClick={() => onMove(shiftDay(date, 1))} className="flex size-11 items-center justify-center"><ChevronRight size={18} /></button>
        <Dialog.Close aria-label="닫기" className="ml-auto flex size-11 items-center justify-center"><X size={20} /></Dialog.Close>
      </div>
      <Dialog.Description className="mb-3 text-caption text-ink-sub">조회한 공휴일·주변 행사·입고 예정 일정이에요.</Dialog.Description>
      <div className="overflow-y-auto">
        {notices.map((notice) => <p key={notice} className="mb-2 text-caption text-amber-800">{notice}</p>)}
        {!events.length && <p className="py-6 text-label text-ink-sub">{emptyText}</p>}
        {events.map((event) => <div key={event.id} className="border-b border-line py-3">
          <p className="font-bold text-ink">{event.mock ? '[시연] ' : ''}{event.title}{event.purchaseOrderId ? ` · #${event.purchaseOrderId}` : ''}</p>
          <p className="mt-1 text-label text-ink-sub">{eventType(event.type).label} · {formatCalendarDate(event.startDate)}{event.endDate !== event.startDate ? ` – ${formatCalendarDate(event.endDate)}` : ''}</p>
          <p className="mt-1 text-caption text-ink-sub">{event.description}</p>
          {event.purchaseOrderId && <Link to="/orders" className="inline-flex min-h-11 items-center text-label font-bold text-woori-deep">발주 목록 보기 ›</Link>}
        </div>)}
      </div>
    </Dialog.Content>
  </Dialog.Portal>
}
