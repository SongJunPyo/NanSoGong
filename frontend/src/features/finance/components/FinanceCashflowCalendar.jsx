import { useId, useRef, useState } from 'react'
import { Card, P, Pill } from '@/components/common/ui'
import { Sheet } from '@/components/ui/sheet'
import { InlineError } from '@/components/ui/inline-error'
import { Spinner } from '@/components/ui/loading'
import SalesCashflowTransactions from '@/features/sales/components/SalesCashflowTransactions'
import { cashflowConnectionNotice, cashflowDayKnown, cashflowDayLabel } from '@/utils/cashflow'
import { formatCalendarDate, formatCashflowAmount, formatCashflowSyncedAt, todayDateKey } from '@/utils/format'
import { financeCalendarEntry } from '../financeModel'
import { useFinanceCalendar } from '../queries'
import { financeOriginNotice } from '../financeOrigin'
import FinanceCalendarGrid, { FinanceCalendarMonthPicker } from './FinanceCalendarGrid'

const ACTION = 'inline-flex min-h-11 cursor-pointer items-center justify-center gap-1 rounded-xl px-2 text-caption font-bold text-woori-deep transition-colors hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-woori-blue disabled:cursor-not-allowed disabled:opacity-40'


export default function FinanceCashflowCalendar({ today = todayDateKey(), plannedDays = [], planThrough, planPending = false, planError, onRetryPlan, onEditExpenses }) {
  const [month, setMonth] = useState(() => today.slice(0, 7))
  const [selected, setSelected] = useState(today)
  const [detailOpen, setDetailOpen] = useState(false)
  const [isExpanded, setIsExpanded] = useState(true)
  const contentId = useId()
  const trigger = useRef(null)
  const query = useFinanceCalendar(month)
  const data = query.data
  const days = new Map(data?.days.map((day) => [day.date, day]))
  const plans = new Map(plannedDays.map((day) => [day.date, day]))
  const detail = days.get(selected)
  const selectedPlan = plans.get(selected)
  const missingCount = data?.days.filter((day) => !cashflowDayKnown(day)).length ?? 0
  const connectionNotice = data ? cashflowConnectionNotice(data.connections) : ''
  const lastInput = new Date(`${today}T00:00:00Z`)
  lastInput.setUTCDate(lastInput.getUTCDate() + 29)
  const canEdit = selected >= today && selected <= lastInput.toISOString().slice(0, 10)
  const changeMonth = (next) => {
    setDetailOpen(false); setSelected(next === today.slice(0, 7) ? today : `${next}-01`); setMonth(next)
  }
  const close = () => { setDetailOpen(false); requestAnimationFrame(() => { if (trigger.current?.isConnected) trigger.current.focus({ preventScroll: true }) }) }
  const showDetail = (event, date) => { trigger.current = event.currentTarget; setSelected(date); setDetailOpen(true) }
  const entryLabel = (entry) => `${entry.kind === 'PLAN' ? '입금 예정' : '입금 기록'} ${formatCashflowAmount(entry.inAmount)}, ${entry.kind === 'PLAN' ? '지출 예정' : '출금 기록'} ${formatCashflowAmount(entry.outAmount)}${entry.kind === 'PLAN' && entry.incomplete ? ', 예상 입금 일부 확인 필요' : ''}`

  return <section aria-labelledby="funds-calendar-title" className="flex min-w-0 flex-col gap-3 rounded-card border border-line bg-white p-3 sm:p-5">
    <FinanceCalendarMonthPicker month={month} onChange={changeMonth} isExpanded={isExpanded} contentId={contentId} onToggle={() => { setIsExpanded((current) => !current); setDetailOpen(false) }} />
    <div id={contentId} hidden={!isExpanded} className={`${isExpanded ? 'flex' : 'hidden'} flex-col gap-2`}>
      {query.isPending && <Spinner showLabel label="저장된 입출금을 조회 중이에요" />}
      {query.isError && <Card tone="warn"><InlineError>{query.error.message}</InlineError>{data && <P small>이전에 조회한 입출금 기록을 표시하고 있어요.</P>}<button type="button" disabled={query.isFetching} className={ACTION} onClick={() => query.refetch()}>입출금 다시 조회</button></Card>}
      {planPending && <p role="status" className="text-caption text-ink-sub">입금·지출 예정 내역을 불러오고 있어요.</p>}
      {planError && <div role="alert" className="rounded-xl bg-warning-bg p-3 text-caption text-ink-sub">{planError.message}<button type="button" className={ACTION} onClick={onRetryPlan}>예정 내역 다시 조회</button></div>}
      <FinanceCalendarGrid month={month} today={today} selected={selected} onSelect={showDetail}
        entryForDate={(date) => financeCalendarEntry(days.get(date), plans.get(date))}
        labelForDate={(date, entry) => entry.kind === 'UNKNOWN' ? cashflowDayLabel({ date }, data ?? {}) : entryLabel(entry)} />
    </div>

    <Sheet open={detailOpen} onOpenChange={(open) => { if (!open) close() }} title={`${formatCalendarDate(selected)} 자금 내역`} description="저장된 입출금 기록과 정산·지출 예정액을 구분해요.">
      {detailOpen && <div className="flex flex-col gap-4 pb-5">
        <p role="status" className="rounded-input bg-woori-tint p-3 text-caption text-ink-sub">{financeOriginNotice(data?.origin)}</p>
        {!cashflowDayKnown(detail) && <div><Pill tone="gray">{cashflowDayLabel({ date: selected }, data ?? {})}</Pill><p className="mt-2 text-caption text-ink-sub">받은 자료가 없어 이 날짜의 입출금을 0원으로 확정할 수 없어요.</p></div>}
        <dl className="grid grid-cols-2 gap-3 rounded-input bg-surface-muted p-3 text-caption"><div><dt>입금 기록</dt><dd className="num mt-1 font-bold text-woori-deep">{formatCashflowAmount(detail?.inAmount, true)}</dd></div><div><dt>출금 기록</dt><dd className="num mt-1 font-bold text-danger">{formatCashflowAmount(detail?.outAmount == null ? null : -detail.outAmount)}</dd></div></dl>
        {selectedPlan && <section className="rounded-card bg-woori-tint p-4"><h3 className="mb-3 text-label font-bold text-ink">이 날짜의 자금 계획</h3><dl className="grid grid-cols-2 gap-3 text-caption"><div><dt>정산 입금 예정</dt><dd className="num mt-1 font-bold text-woori-deep">{formatCashflowAmount(selectedPlan.settlement)}</dd></div><div><dt>지출 예정</dt><dd className="num mt-1 font-bold text-danger">{formatCashflowAmount(selectedPlan.expense)}</dd></div><div><dt>예상 매출에서 반영한 입금</dt><dd className="num mt-1 font-bold text-ink">{formatCashflowAmount(selectedPlan.estimatedReceipt)}</dd></div><div><dt>계산한 잔액</dt><dd className="num mt-1 font-bold text-ink">{formatCashflowAmount(selectedPlan.balance)}</dd></div></dl><p className="mt-3 text-caption text-ink-sub">예정액은 아직 실제 거래로 확정되지 않은 금액이에요.</p></section>}
        {onEditExpenses && canEdit && <button type="button" className={ACTION} onClick={() => onEditExpenses(selected)}>지출 일정 추가/수정</button>}
        {planThrough && <p className="text-caption text-ink-sub">예정 조회 {formatCalendarDate(today)}~{formatCalendarDate(planThrough)}</p>}
      {data && <details className="rounded-xl border border-line px-3 text-caption text-ink-sub"><summary className="min-h-11 cursor-pointer content-center font-semibold">입출금 기록 합계·수신 상태</summary><div className="flex flex-col gap-2 pb-3"><p>입금 {formatCashflowAmount(data.inAmount, true)} · 출금 {formatCashflowAmount(data.outAmount == null ? null : -data.outAmount)}</p>{connectionNotice && <p role="status" className="text-warning">{connectionNotice}</p>}{missingCount > 0 && <p>미수신·확인 불가 {missingCount}일 · 기록 합계는 받은 내역만 반영해요.</p>}<p>마지막 금융 기록 수신 · {formatCashflowSyncedAt(data.syncedUntil)}</p></div></details>}
        <SalesCashflowTransactions key={selected} date={selected} />
      </div>}
    </Sheet>
  </section>
}
