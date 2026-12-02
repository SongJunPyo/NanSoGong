import { ChevronLeft, ChevronRight } from 'lucide-react'
import { Card, HeadRow, Pill, P } from '@/components/common/ui'
import { WeekHeader } from './CalendarParts'
import { cashflowDayKnown, cashflowDayLabel, cashflowMonthCells, shiftCashflowMonth } from '@/utils/cashflow'
import { formatCalendarDate, formatCalendarMonth, formatCashflowAmount, formatCashflowCompact, todayDateKey } from '@/utils/format'

export default function SalesCashflowCalendar({ data, range, month, onMonthChange, selected, onSelect }) {
  const records = new Map(data.days.map((day) => [day.date, day]))
  return (
    <Card tone="line" gap="gap-4" pad="p-3 sm:p-5">
      <HeadRow title="입출금 캘린더" size="text-base"><Pill>금융 거래일 기준</Pill></HeadRow>
      <div className="flex items-center justify-between gap-2">
        <button type="button" aria-label="이전 달" disabled={month <= '1000-01'} onClick={() => onMonthChange(shiftCashflowMonth(month, -1))}
          className="flex size-11 items-center justify-center rounded-input text-ink disabled:opacity-30 focus-visible:outline-2 focus-visible:outline-woori-blue"><ChevronLeft size={20} /></button>
        <p aria-live="polite" className="text-label font-bold text-ink">{formatCalendarMonth(`${month}-01`)}</p>
        <button type="button" aria-label="다음 달" disabled={month >= todayDateKey().slice(0, 7)} onClick={() => onMonthChange(shiftCashflowMonth(month, 1))}
          className="flex size-11 items-center justify-center rounded-input text-ink disabled:opacity-30 focus-visible:outline-2 focus-visible:outline-woori-blue"><ChevronRight size={20} /></button>
      </div>
      <WeekHeader />
      <div className="grid grid-cols-7 gap-0.5 sm:gap-1">
        {cashflowMonthCells(month).map((date, index) => {
          if (!date) return <div key={`blank-${index}`} aria-hidden="true" />
          const day = records.get(date)
          const outside = date < range.from || date > range.to
          const known = cashflowDayKnown(day)
          const label = outside ? '조회 기간 밖' : cashflowDayLabel(day ?? { date }, data)
          const active = date === selected
          const detail = known ? `입금 ${formatCashflowAmount(day.inAmount)}, 출금 ${formatCashflowAmount(day.outAmount)}` : label
          return (
            <button key={date} type="button" disabled={outside} aria-pressed={active} title={detail}
              aria-label={`${formatCalendarDate(date)} ${detail}`} onClick={() => onSelect(date)}
              className={`flex min-h-20 min-w-0 flex-col items-center gap-1 rounded-input px-0.5 py-2 text-[10px] leading-tight focus-visible:outline-2 focus-visible:outline-woori-blue sm:text-[11px] ${active ? 'bg-woori-deep text-white' : outside ? 'text-ink-mute opacity-40' : 'bg-surface-muted text-ink hover:bg-woori-tint'}`}>
              <span className="mb-1 text-caption font-bold">{Number(date.slice(-2))}</span>
              {outside ? <span>—</span> : known ? <>
                <span className={`num break-all text-center ${active ? 'text-white' : 'text-woori-deep'}`}>{formatCashflowCompact(day.inAmount, 'IN')}</span>
                <span className={`num break-all text-center ${active ? 'text-white' : 'text-danger'}`}>{formatCashflowCompact(day.outAmount, 'OUT')}</span>
              </> : <span className="break-keep text-center">{label}</span>}
            </button>
          )
        })}
      </div>
      <P tone="mute" small>달력 금액은 만원 단위예요. 날짜를 누르면 정확한 금액과 거래 내역을 볼 수 있어요. 조회 기간 밖의 달로 이동하면 그 달을 새로 조회해요. 미수신은 0원이 아니에요.</P>
    </Card>
  )
}
