import { ChevronDown, ChevronLeft, ChevronRight } from 'lucide-react'
import { cashflowMonthCells, shiftCashflowMonth } from '@/utils/cashflow'
import { won } from '@/lib/format'
import { financeCalendarDateLabel } from '../financeModel'

const NAV_CLASS = 'grid size-9 shrink-0 cursor-pointer place-items-center rounded-lg text-ink-sub hover:bg-woori-tint hover:text-woori-deep disabled:cursor-not-allowed disabled:opacity-30 focus-visible:outline-2 focus-visible:outline-woori-blue'

export function FinanceCalendarMonthPicker({ month, onChange, isExpanded, onToggle, contentId, titleId = 'funds-calendar-title', showTitle = true }) {
  return <div className="flex min-w-0 flex-wrap items-center gap-x-2">
    {showTitle && <h2 id={titleId} className="text-h2 font-bold text-ink"><button type="button" aria-expanded={isExpanded} aria-controls={contentId} onClick={onToggle} className="inline-flex min-h-11 cursor-pointer items-center gap-1 rounded-lg text-left hover:text-woori-deep focus-visible:outline-2 focus-visible:outline-woori-blue">자금 흐름 캘린더<ChevronDown size={15} aria-hidden="true" className={`text-ink-sub transition-transform ${isExpanded ? 'rotate-180' : ''}`} /></button></h2>}
    <div className={`${showTitle ? 'ml-auto' : 'mx-auto'} flex items-center`}><button type="button" aria-label="이전 달" className={NAV_CLASS} disabled={month === '1900-01'} onClick={() => onChange(shiftCashflowMonth(month, -1))}><ChevronLeft size={17} aria-hidden="true" /></button><span aria-live="polite" className="rounded-full bg-woori-tint px-2 py-1 text-[12px] font-bold whitespace-nowrap text-woori-deep">{Number(month.slice(0, 4))}년 {Number(month.slice(5))}월</span><button type="button" aria-label="다음 달" className={NAV_CLASS} disabled={month === '2100-12'} onClick={() => onChange(shiftCashflowMonth(month, 1))}><ChevronRight size={17} aria-hidden="true" /></button></div>
  </div>
}

// 칸에서는 만원 미만을 버려 표시하고 원 단위 원본은 날짜 상세에서 표시한다.
const calendarValue = (amount) => {
  if (!Number.isFinite(amount) || amount < 0) return '—'
  const value = Math.trunc(amount / 10000)
  return amount > 0 && value === 0 ? '<1만' : `${won(value)}만`
}

/** 조회 화면과 목업이 같은 날짜 칸·금액 표시를 공유한다. 금융 API를 호출하지 않는다. */
export default function FinanceCalendarGrid({ month, today, selected, onSelect, entryForDate, labelForDate }) {
  return <div>
    <div className="mb-1 grid grid-cols-7 text-center text-[11px] font-bold sm:text-caption" aria-hidden="true">{['일', '월', '화', '수', '목', '금', '토'].map((day, index) => <span key={day} className={index === 0 ? 'text-danger' : index === 6 ? 'text-woori-deep' : 'text-ink-sub'}>{day}</span>)}</div>
    <div className="grid grid-cols-7 gap-x-1 gap-y-0.5 sm:gap-x-2">
      {cashflowMonthCells(month).map((date, index) => {
        if (!date) return <div key={`empty-${index}`} aria-hidden="true" className="min-h-[52px]" />
        const entry = entryForDate(date)
        const label = labelForDate(date, entry)
        return <button key={date} type="button" onClick={(event) => onSelect(event, date)} aria-label={`${financeCalendarDateLabel(date, today)} ${label} 상세`} title={label} aria-current={date === today ? 'date' : undefined} aria-pressed={date === selected}
          className={`flex min-h-[52px] min-w-0 cursor-pointer flex-col rounded-lg border border-transparent p-1 text-left transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue  ${date === today || date === selected ? 'bg-woori-tint' : 'bg-white hover:bg-surface-muted'}`}>
          <span className="flex w-full flex-wrap items-center justify-between gap-0.5"><span className={`text-[13px] font-bold sm:text-label ${date === today || date === selected ? 'text-woori-deep' : 'text-ink'}`}>{Number(date.slice(-2))}</span>{date === today && <span className="hidden rounded-full bg-woori-blue/10 px-1.5 text-[10px] font-bold text-woori-deep sm:inline">오늘</span>}</span>
          <span className="flex w-full min-w-0 flex-col gap-0.5 pt-1 text-[9px] font-semibold leading-snug tracking-tight min-[360px]:text-[10px] sm:text-caption">
            {entry.kind === 'UNKNOWN' ? <span className="text-ink-mute">—</span> : <>
              {entry.inAmount > 0 && <span className="num whitespace-nowrap text-woori-deep">{calendarValue(entry.inAmount)}</span>}
              {entry.outAmount > 0 && <span className="num whitespace-nowrap text-danger">{calendarValue(entry.outAmount)}</span>}
              {entry.kind === 'RECORD' && entry.inAmount === 0 && entry.outAmount === 0 && <span className="text-ink-sub">0</span>}
              {entry.kind === 'PLAN' && entry.incomplete && <span aria-label="예상 입금 미확인" title="예상 입금 미확인" className="text-ink-mute">—</span>}
            </>}
          </span>
        </button>
      })}
    </div>
  </div>
}
