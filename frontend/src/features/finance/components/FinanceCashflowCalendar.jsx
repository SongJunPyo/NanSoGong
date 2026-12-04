import { useId, useRef, useState } from 'react'
import { CalendarDays, ChevronDown, ChevronLeft, ChevronRight, RefreshCw } from 'lucide-react'
import { Card, P, Pill } from '@/components/common/ui'
import { Sheet } from '@/components/ui/sheet'
import { InlineError } from '@/components/ui/inline-error'
import { Spinner } from '@/components/ui/loading'
import SalesCashflowTransactions from '@/features/sales/components/SalesCashflowTransactions'
import { cashflowConnectionNotice, cashflowDayKnown, cashflowDayLabel, cashflowMonthCells, shiftCashflowMonth } from '@/utils/cashflow'
import { formatCalendarDate, formatCashflowAmount, formatCashflowSyncedAt, todayDateKey } from '@/utils/format'
import { financeCalendarAmount } from '../financeModel'
import { useFinanceCalendar } from '../queries'
import { financeOriginNotice } from '../financeOrigin'

export default function FinanceCashflowCalendar({ plannedDays = [] }) {
  const today = todayDateKey()
  const [month, setMonth] = useState(() => today.slice(0, 7))
  const [selected, setSelected] = useState(null)
  const [isExpanded, setIsExpanded] = useState(false)
  const contentId = useId()
  const trigger = useRef(null)
  const query = useFinanceCalendar(month)
  const data = query.data
  const days = new Map(data?.days.map((day) => [day.date, day]))
  const detail = days.get(selected)
  const plans = new Map(plannedDays.map((day) => [day.date, day]))
  const selectedPlan = plans.get(selected)
  const missingCount = data?.days.filter((day) => !cashflowDayKnown(day)).length ?? 0
  const connectionNotice = data ? cashflowConnectionNotice(data.connections) : ''
  const changeMonth = (offset) => { setSelected(null); setMonth(shiftCashflowMonth(month, offset)) }
  const close = () => {
    setSelected(null)
    requestAnimationFrame(() => { if (trigger.current?.isConnected) trigger.current.focus({ preventScroll: true }) })
  }
  const navClass = 'flex size-11 shrink-0 items-center justify-center rounded-input border border-line text-ink disabled:opacity-30 focus-visible:outline-2 focus-visible:outline-woori-blue'
  return <section aria-labelledby="funds-calendar-title" className="flex min-w-0 flex-col gap-4 rounded-card border border-line p-3 sm:p-5">
    <div className="flex flex-wrap items-center justify-between gap-2">
      <h2 id="funds-calendar-title" className="text-h2 font-bold text-ink"><button type="button" aria-expanded={isExpanded} aria-controls={contentId} aria-label={`자금 흐름 캘린더 ${isExpanded ? '접기' : '펼치기'}`} onClick={() => { setIsExpanded((current) => !current); setSelected(null) }} className="flex min-h-11 cursor-pointer items-center gap-2 rounded-lg text-left transition-colors hover:text-woori-deep focus-visible:outline-2 focus-visible:outline-woori-blue"><CalendarDays size={21} className="shrink-0 text-woori-blue" aria-hidden="true" />자금 흐름 캘린더<ChevronDown size={18} aria-hidden="true" className={`shrink-0 text-ink-sub transition-transform motion-reduce:transition-none ${isExpanded ? 'rotate-180' : ''}`} /></button></h2>
      {isExpanded && <button type="button" disabled={query.isFetching} onClick={() => query.refetch()} className="inline-flex min-h-11 items-center gap-1 rounded-input px-1 text-caption font-bold text-woori-deep disabled:opacity-50"><RefreshCw size={14} aria-hidden="true" className={query.isFetching ? 'animate-spin' : undefined} />{query.isFetching ? '조회 중…' : '새로고침'}</button>}
    </div>
    <div id={contentId} hidden={!isExpanded} className={`${isExpanded ? 'flex' : 'hidden'} flex-col gap-4`}>
    <div className="flex items-center justify-between gap-2">
      <button type="button" aria-label="이전 달" className={navClass} disabled={month === '1900-01'} onClick={() => changeMonth(-1)}><ChevronLeft size={19} aria-hidden="true" /></button>
      <h3 aria-live="polite" className="text-body font-bold">{Number(month.slice(0, 4))}년 {Number(month.slice(5))}월</h3>
      <button type="button" aria-label="다음 달" className={navClass} disabled={month === '2100-12'} onClick={() => changeMonth(1)}><ChevronRight size={19} aria-hidden="true" /></button>
    </div>
    {query.isPending && <div role="status" className="py-10"><Spinner showLabel label="저장된 입출금을 조회 중이에요" /></div>}
    {query.isError && <Card tone="warn"><InlineError>{query.error.message}</InlineError>{data && <P small>이전에 조회한 자료를 표시하고 있어요.</P>}<button type="button" disabled={query.isFetching} className="min-h-11 self-start rounded-input border border-line px-3 text-label font-bold text-woori-deep" onClick={() => query.refetch()}>입출금 다시 조회</button></Card>}
    {data && <>
      <p role="status" className="rounded-input bg-woori-tint p-3 text-caption text-ink-sub">{financeOriginNotice(data.origin)}</p>
      {connectionNotice && <p role="status" className="rounded-input bg-warning-bg p-3 text-caption text-warning">{connectionNotice}</p>}
      <dl className="grid grid-cols-2 gap-2 rounded-input bg-surface-muted p-3 text-caption">
        <div><dt className="text-ink-sub">입금 · 받은 내역 합계</dt><dd className="num mt-1 break-words font-bold text-woori-deep">{formatCashflowAmount(data.inAmount, true)}</dd></div>
        <div><dt className="text-ink-sub">출금 · 받은 내역 합계</dt><dd className="num mt-1 break-words font-bold text-danger">{formatCashflowAmount(data.outAmount == null ? null : -data.outAmount)}</dd></div>
      </dl>
      {missingCount > 0 && <p role="status" className="text-caption text-ink-sub">미수신·확인 불가 {missingCount}일 · 합계는 받은 내역만 반영해요.</p>}
      <div>
        <div className="mb-2 grid grid-cols-7 text-center text-caption text-ink-sub" aria-hidden="true">{['일', '월', '화', '수', '목', '금', '토'].map((day) => <span key={day}>{day}</span>)}</div>
        <div className="grid grid-cols-7 gap-0.5 sm:gap-1.5">
          {cashflowMonthCells(month).map((date, index) => {
            if (!date) return <div key={`empty-${index}`} />
            const day = days.get(date)
            const known = cashflowDayKnown(day)
            const plan = plans.get(date)
            const hasPlan = plan && (plan.settlement > 0 || plan.estimatedReceipt > 0 || plan.expense > 0)
            const originalLabel = known ? `입금 ${formatCashflowAmount(day.inAmount)}, 출금 ${formatCashflowAmount(day.outAmount)}` : cashflowDayLabel({ date }, data)
            const label = hasPlan ? `${originalLabel}, 정산 예정 ${formatCashflowAmount(plan.settlement)}, 매출 예상 입금 ${formatCashflowAmount(plan.estimatedReceipt)}, 지출 예정 ${formatCashflowAmount(plan.expense)}` : originalLabel
            return <button key={date} type="button" onClick={(event) => { trigger.current = event.currentTarget; setSelected(date) }} aria-label={`${formatCalendarDate(date)} ${label} 상세`} title={label} aria-current={date === today ? 'date' : undefined}
              className={`flex min-h-[86px] min-w-0 flex-col items-center gap-1 rounded-lg px-0.5 py-2 text-[10px] sm:min-h-24 sm:text-caption focus-visible:outline-2 focus-visible:outline-woori-blue ${date === today ? 'bg-woori-tint ring-1 ring-inset ring-woori-blue' : 'bg-surface-muted/60 hover:bg-woori-tint'}`}>
              <span className={`mb-1 text-label font-bold ${date === today ? 'text-woori-deep' : 'text-ink'}`}>{Number(date.slice(-2))}</span>
              {!known ? <span className="text-ink-mute">—</span> : <>
                {day.inAmount > 0 && <span className="num w-full text-center text-[9px] leading-snug text-woori-deep [overflow-wrap:anywhere] min-[360px]:text-[10px] sm:text-caption">{financeCalendarAmount(day.inAmount, 'IN')}</span>}
                {day.outAmount > 0 && <span className="num w-full text-center text-[9px] leading-snug text-danger [overflow-wrap:anywhere] min-[360px]:text-[10px] sm:text-caption">{financeCalendarAmount(day.outAmount, 'OUT')}</span>}
                {Number(day.inAmount) === 0 && Number(day.outAmount) === 0 && <span className="text-ink-sub">0</span>}
              </>}
              {hasPlan && <span className="mt-1 flex w-full min-w-0 flex-col gap-0.5 border-t border-line pt-1 text-[9px] leading-snug min-[360px]:text-[10px] sm:text-caption">
                {plan.settlement > 0 && <span className="text-woori-deep [overflow-wrap:anywhere]">입금 예정 {financeCalendarAmount(plan.settlement, 'IN')}</span>}
                {plan.estimatedReceipt > 0 && <span className="text-woori-blue [overflow-wrap:anywhere]">예상 {financeCalendarAmount(plan.estimatedReceipt, 'IN')}</span>}
                {plan.expense > 0 && <span className="text-danger [overflow-wrap:anywhere]">지출 예정 {financeCalendarAmount(plan.expense, 'OUT')}</span>}
              </span>}
            </button>
          })}
        </div>
      </div>
      <P small tone="mute">입출금 기록과 앞으로의 예정액을 나눠 보여드려요. 예상 입금은 직접 정한 매출 반영 조건을 따른 금액이에요. 날짜를 누르면 정확한 금액을 볼 수 있어요.</P>
      <p className="text-caption text-ink-sub">마지막 금융 기록 수신 · {formatCashflowSyncedAt(data.syncedUntil)}</p>
    </>}
    </div>
    <Sheet open={Boolean(detail)} onOpenChange={(open) => { if (!open) close() }} title={detail ? `${formatCalendarDate(detail.date)} 자금 내역` : '자금 내역'} description="금융 거래일 기준 · 서버에 저장된 입출금 내역이에요.">
      {detail && <div className="flex flex-col gap-4 pb-5">
        <p role="status" className="rounded-input bg-woori-tint p-3 text-caption text-ink-sub">{financeOriginNotice(data.origin)}</p>
        {!cashflowDayKnown(detail) && <div><Pill tone="gray">{cashflowDayLabel(detail, data)}</Pill><p className="mt-2 text-caption text-ink-sub">받은 자료가 없어 이 날짜의 입출금을 0원으로 확정할 수 없어요.</p></div>}
        <dl className="grid grid-cols-2 gap-3 rounded-input bg-surface-muted p-3 text-caption"><div><dt>입금</dt><dd className="num mt-1 font-bold text-woori-deep">{formatCashflowAmount(detail.inAmount, true)}</dd></div><div><dt>출금</dt><dd className="num mt-1 font-bold text-danger">{formatCashflowAmount(detail.outAmount == null ? null : -detail.outAmount)}</dd></div></dl>
        {selectedPlan && <section className="rounded-card bg-woori-tint p-4"><h3 className="mb-3 text-label font-bold text-ink">이 날짜의 자금 계획</h3><dl className="grid grid-cols-2 gap-3 text-caption"><div><dt>정산 입금 예정</dt><dd className="num mt-1 font-bold text-woori-deep">{formatCashflowAmount(selectedPlan.settlement)}</dd></div><div><dt>지출 예정</dt><dd className="num mt-1 font-bold text-danger">{formatCashflowAmount(selectedPlan.expense)}</dd></div><div><dt>예상 매출에서 반영한 입금</dt><dd className="num mt-1 font-bold text-ink">{formatCashflowAmount(selectedPlan.estimatedReceipt)}</dd></div><div><dt>계산한 잔액</dt><dd className="num mt-1 font-bold text-ink">{formatCashflowAmount(selectedPlan.balance)}</dd></div></dl><p className="mt-3 text-caption text-ink-sub">예정액은 아직 실제 거래로 확정되지 않은 금액이에요.</p></section>}
        <SalesCashflowTransactions key={detail.date} date={detail.date} />
      </div>}
    </Sheet>
  </section>
}
