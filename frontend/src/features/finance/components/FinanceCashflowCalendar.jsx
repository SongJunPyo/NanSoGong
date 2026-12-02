import { useRef, useState } from 'react'
import { CalendarDays, ChevronLeft, ChevronRight } from 'lucide-react'
import { Card, P } from '@/components/common/ui'
import { Sheet } from '@/components/ui/sheet'
import { InlineError } from '@/components/ui/inline-error'
import { cashflowMonthCells, shiftCashflowMonth } from '@/utils/cashflow'
import { formatCalendarDate, formatCashflowAmount, todayDateKey } from '@/utils/format'
import { financeCalendarAmount } from '../financeModel'
import { useFinanceCalendar } from '../queries'

export default function FinanceCashflowCalendar() {
  const today = todayDateKey()
  const [month, setMonth] = useState(() => today.slice(0, 7))
  const [selected, setSelected] = useState(null)
  const trigger = useRef(null)
  const query = useFinanceCalendar(month)
  const data = query.data
  const days = new Map(data?.days.map((day) => [day.date, day]))
  const detail = days.get(selected)
  const changeMonth = (offset) => { setSelected(null); setMonth(shiftCashflowMonth(month, offset)) }
  const close = () => {
    setSelected(null)
    requestAnimationFrame(() => { if (trigger.current?.isConnected) trigger.current.focus({ preventScroll: true }) })
  }
  const navClass = 'flex size-11 shrink-0 items-center justify-center rounded-input border border-line text-ink disabled:opacity-30 focus-visible:outline-2 focus-visible:outline-woori-blue'
  return <section aria-labelledby="funds-calendar-title" className="min-w-0 rounded-card border border-line p-3 sm:p-5">
    <h2 id="funds-calendar-title" className="flex items-center gap-2 text-h2 font-bold text-ink"><CalendarDays size={21} className="text-woori-blue" aria-hidden="true" />자금 흐름 캘린더</h2>
    <div className="my-5 flex items-center justify-between gap-2">
      <button type="button" aria-label="이전 달" className={navClass} disabled={month === '1900-01'} onClick={() => changeMonth(-1)}><ChevronLeft size={19} aria-hidden="true" /></button>
      <h3 aria-live="polite" className="text-body font-bold">{Number(month.slice(0, 4))}년 {Number(month.slice(5))}월</h3>
      <button type="button" aria-label="다음 달" className={navClass} disabled={month === '2100-12'} onClick={() => changeMonth(1)}><ChevronRight size={19} aria-hidden="true" /></button>
    </div>
    {query.isPending ? <p role="status" className="py-12 text-center text-label text-ink-sub">자금 내역을 불러오는 중이에요…</p>
      : query.isError ? <Card><InlineError>{query.error.message}</InlineError><button type="button" className={navClass} onClick={() => query.refetch()}>재시도</button></Card>
        : <>
          <dl className="mb-5 grid grid-cols-2 gap-2 rounded-input bg-surface-muted p-3 text-caption">
            <div><dt className="text-ink-sub">입금 예시</dt><dd className="num mt-1 break-words font-bold text-woori-deep">{formatCashflowAmount(data.days.reduce((sum, day) => sum + day.inAmount, 0), true)}</dd></div>
            <div><dt className="text-ink-sub">출금 예시</dt><dd className="num mt-1 break-words font-bold text-danger">{formatCashflowAmount(-data.days.reduce((sum, day) => sum + day.outAmount, 0))}</dd></div>
          </dl>
          <div className="mb-2 grid grid-cols-7 text-center text-caption text-ink-sub" aria-hidden="true">{['일', '월', '화', '수', '목', '금', '토'].map((day) => <span key={day}>{day}</span>)}</div>
          <div className="grid grid-cols-7 gap-0.5 sm:gap-1.5">
            {cashflowMonthCells(month).map((date, index) => {
              if (!date) return <div key={`empty-${index}`} />
              const day = days.get(date)
              return <button key={date} type="button" onClick={(event) => { trigger.current = event.currentTarget; setSelected(date) }}
                aria-label={`${formatCalendarDate(date)} 입금 ${formatCashflowAmount(day.inAmount)}, 출금 ${formatCashflowAmount(day.outAmount)} 예시 상세`}
                aria-current={date === today ? 'date' : undefined}
                className={`flex min-h-[86px] min-w-0 flex-col items-center gap-1 rounded-lg px-0.5 py-2 text-[10px] sm:min-h-24 sm:text-caption focus-visible:outline-2 focus-visible:outline-woori-blue ${date === today ? 'bg-woori-tint ring-1 ring-inset ring-woori-blue' : 'bg-surface-muted/60 hover:bg-woori-tint'}`}>
                <span className={`mb-1 text-label font-bold ${date === today ? 'text-woori-deep' : 'text-ink'}`}>{Number(date.slice(-2))}</span>
                {day.inAmount > 0 && <span className="num whitespace-nowrap text-woori-deep">{financeCalendarAmount(day.inAmount, 'IN')}</span>}
                {day.outAmount > 0 && <span className="num whitespace-nowrap text-danger">{financeCalendarAmount(day.outAmount, 'OUT')}</span>}
                {!day.transactions.length && <span className="text-ink-mute">—</span>}
              </button>
            })}
          </div>
          <div className="mt-4"><P small tone="mute">날짜를 누르면 예시 내역을 볼 수 있어요. 큰 금액은 만원 단위로 줄여 표시해요.</P></div>
        </>}
    <Sheet open={Boolean(detail)} onOpenChange={(open) => { if (!open) close() }} title={detail ? `${formatCalendarDate(detail.date)} 자금 내역` : '자금 내역'} description="CODEF 연동을 가정한 시연 데이터예요. 실제 통장 거래가 아니에요.">
      {detail && <div className="flex flex-col gap-3 pb-5">{detail.transactions.length ? detail.transactions.map((item) => <div key={item.id} className="flex items-center justify-between gap-3 border-b border-line py-3 text-label"><span>{item.description}</span><strong className={`num shrink-0 ${item.direction === 'OUT' ? 'text-danger' : 'text-woori-deep'}`}>{formatCashflowAmount(item.direction === 'OUT' ? -item.amount : item.amount, true)}</strong></div>) : <p className="text-label text-ink-sub">이 날짜에는 예시 내역이 없어요.</p>}</div>}
    </Sheet>
  </section>
}
