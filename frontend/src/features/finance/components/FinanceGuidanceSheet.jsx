import { useState } from 'react'
import { Link } from 'react-router-dom'
import { ExternalLink, Plus, Trash2 } from 'lucide-react'
import { Sheet } from '@/components/ui/sheet'
import { InlineError } from '@/components/ui/inline-error'
import { formatCalendarDate, formatCashflowAmount } from '@/utils/format'
import { EXPENSE_LABELS, FINANCE_ACTION, FINANCE_INPUT, FINANCE_PRIMARY, FUNDING_LINKS, fundsNumber } from '../fundsPlanModel'

export default function FinanceGuidanceSheet({ open, onClose, data, input, onApply, expenseDate }) {
  return <Sheet open={open} onOpenChange={(next) => { if (!next) onClose() }} title={expenseDate ? '지출 일정 추가/수정' : '부족한 자금 미리 대비'} description={expenseDate ? `${formatCalendarDate(expenseDate)}에 결제할 예정 내역을 확인해 주세요.` : '현재 쓸 수 있는 잔액과 앞으로 결제할 날짜를 알려 주세요.'}>
    {open && <PlanForm data={data} input={input} onApply={onApply} expenseDate={expenseDate} />}
  </Sheet>
}

function PlanForm({ data, input, onApply, expenseDate }) {
  const [balance, setBalance] = useState(input.openingBalance ?? '')
  const [minimum, setMinimum] = useState(input.operatingMinimum)
  const [includeForecast, setIncludeForecast] = useState(input.depositDelayDays != null)
  const [delay, setDelay] = useState(input.depositDelayDays ?? 2)
  const [rate, setRate] = useState(input.receiptPercentage ?? 100)
  const [dates, setDates] = useState(Object.fromEntries(input.expenseDates.map((row) => [row.expenseId, row.paymentDate])))
  const [extras, setExtras] = useState(input.additionalExpenses)
  const [error, setError] = useState(null)
  const submit = (event) => {
    event.preventDefault()
    try {
      const receiptPercentage = includeForecast ? fundsNumber(rate) : null
      if (receiptPercentage > 100 || !Number.isInteger(Number(delay)) || Number(delay) < 0 || Number(delay) > 14) throw new Error('입금 비율은 0~100%, 입금까지 걸리는 날은 0~14일로 입력해 주세요.')
      const additionalExpenses = extras.map((row) => ({ ...row, label: row.label.trim(), amount: fundsNumber(row.amount) }))
      if (additionalExpenses.some((row) => !row.label || !row.date || row.amount <= 0)) throw new Error('추가 지출의 이름·날짜·금액을 모두 입력해 주세요.')
      const validIds = new Set([...input.expenseDates.map((row) => String(row.expenseId)), ...(data?.expenses ?? []).filter((row) => row.expenseId).map((row) => String(row.expenseId))])
      onApply({ ...input, openingBalance: fundsNumber(balance, { negative: true, optional: Boolean(expenseDate) }), operatingMinimum: fundsNumber(minimum), depositDelayDays: includeForecast ? Number(delay) : null, receiptPercentage, expenseDates: Object.entries(dates).filter(([id, date]) => validIds.has(id) && date).map(([id, paymentDate]) => ({ expenseId: Number(id), paymentDate })), additionalExpenses })
    } catch (cause) { setError(cause.message) }
  }
  return <div className="flex flex-col gap-6 pb-5">
    <form onSubmit={submit} onInvalid={(event) => event.target.closest('details')?.setAttribute('open', '')} className="flex flex-col gap-4">
      {!expenseDate && <><div className="grid grid-cols-2 gap-3">
        <label className="flex min-w-0 flex-col gap-2 text-caption text-ink-sub">지금 쓸 수 있는 잔액 (원)<input required inputMode="decimal" className={FINANCE_INPUT} value={balance} onChange={(e) => setBalance(e.target.value)} placeholder="현재 잔액" /></label>
        <label className="flex min-w-0 flex-col gap-2 text-caption text-ink-sub">남겨 둘 운영자금 (원)<input required inputMode="decimal" className={FINANCE_INPUT} value={minimum} onChange={(e) => setMinimum(e.target.value)} /></label>
      </div>
      <p className="text-caption text-ink-sub">입력한 잔액을 기준으로 계산해요. 실시간 은행 잔액과 자동으로 맞춰지지는 않아요.</p></>}
      <details className="rounded-card bg-surface-muted p-4" open={Boolean(expenseDate) || undefined}>
        <summary className="min-h-11 cursor-pointer content-center text-label font-bold text-ink">등록된 지출의 결제일 확인</summary>
        <p className="my-2 text-caption text-ink-sub">비용이 적용되는 날과 실제 결제일은 다를 수 있어요. 결제일을 확인한 항목만 잔액 계산에 반영해요. 은행 거래에 연결된 비용은 중복 반영하지 않아요.</p>
        {data?.expenses.some((row) => row.suggestedDate) && <button type="button" className={`${FINANCE_ACTION} mb-2`} onClick={() => setDates((current) => ({ ...current, ...Object.fromEntries(data.expenses.filter((row) => row.expenseId && row.suggestedDate).map((row) => [row.expenseId, row.suggestedDate])) }))}>일자 지정 비용의 날짜를 결제일로 사용</button>}
        <div className="flex flex-col gap-3">{(data?.expenses ?? []).filter((row) => row.expenseId).map((row) => <label key={row.expenseId} className="grid grid-cols-[minmax(0,1fr)_minmax(0,140px)] items-center gap-2 border-t border-line pt-3 text-caption">
          <span className="min-w-0 break-words"><strong className="block text-ink">{EXPENSE_LABELS[row.category] ?? '지출'} · {formatCashflowAmount(row.amount)}</strong><span className="text-ink-sub">{row.label || (row.needsPaymentDate ? '결제일을 정해 주세요' : '등록한 일자에 반영해요')}</span></span>
          <input aria-label={`${EXPENSE_LABELS[row.category] ?? '지출'} 결제 예정일`} type="date" min={data.asOfDate} max={addDays(data.asOfDate, 29)} className={`${FINANCE_INPUT} px-2 text-caption`} value={dates[row.expenseId] ?? row.paymentDate ?? ''} onChange={(e) => setDates((current) => ({ ...current, [row.expenseId]: e.target.value }))} />
        </label>)}</div>
        {!data?.expenses.some((row) => row.expenseId) && <p className="py-3 text-caption text-ink-sub">아직 결제할 지출이 등록되지 않았어요.</p>}
        <Link to="/sales/costs/manage" className={`${FINANCE_ACTION} mt-2`}>운영 비용 관리 ›</Link>
      </details>
      <details className="rounded-card bg-surface-muted p-4" open={extras.length > 0 || Boolean(expenseDate)}>
        <summary className="min-h-11 cursor-pointer content-center text-label font-bold text-ink">추가 결제 예정 (선택)</summary>
        <p className="text-caption text-ink-sub">원재료 결제처럼 아직 등록하지 않은 예정액을 더해 보세요. 아래 입력은 이번 계산에만 반영되며 새로고침하거나 화면을 나가면 초기화돼요.</p>
        {extras.map((row, index) => <div key={index} className="flex flex-col gap-2 border-t border-line pt-3">
          <div className="flex gap-2"><input required aria-label={`${index + 1}번째 지출 이름`} maxLength={60} placeholder="예: 원두 대금" className={FINANCE_INPUT} value={row.label} onChange={(e) => setExtras(extras.map((item, i) => i === index ? { ...item, label: e.target.value } : item))} /><button type="button" aria-label={`${index + 1}번째 추가 지출 삭제`} className={FINANCE_ACTION} onClick={() => setExtras(extras.filter((_, i) => i !== index))}><Trash2 size={16} /></button></div>
          <div className="grid grid-cols-2 gap-2"><input required aria-label={`${index + 1}번째 지출 예정일`} type="date" min={data?.asOfDate} max={data?.asOfDate ? addDays(data.asOfDate, 29) : undefined} className={`${FINANCE_INPUT} px-2 text-caption`} value={row.date} onChange={(e) => setExtras(extras.map((item, i) => i === index ? { ...item, date: e.target.value } : item))} /><input required aria-label={`${index + 1}번째 지출 금액 원`} inputMode="decimal" placeholder="금액 (원)" className={FINANCE_INPUT} value={row.amount} onChange={(e) => setExtras(extras.map((item, i) => i === index ? { ...item, amount: e.target.value } : item))} /></div>
        </div>)}
        <button type="button" disabled={extras.length >= 50} className={`${FINANCE_ACTION} self-start`} onClick={() => setExtras([...extras, { label: '', date: expenseDate ?? data?.asOfDate ?? '', amount: '' }])}><Plus size={16} />예정 지출 추가</button>
      </details>
      {!expenseDate && <details className="rounded-card bg-woori-tint p-4" open={includeForecast}>
        <summary className="min-h-11 cursor-pointer content-center text-label font-bold text-ink">예상 매출 반영 (선택)</summary>
        <label className="flex min-h-11 cursor-pointer items-center gap-2 text-label font-bold"><input type="checkbox" checked={includeForecast} onChange={(e) => setIncludeForecast(e.target.checked)} className="size-4 accent-woori-deep" />내일 이후 예상 매출도 반영하기</label>
        {includeForecast && <div className="mt-2 grid grid-cols-2 gap-3">
          <label className="flex min-w-0 flex-col gap-2 text-caption text-ink-sub">매출 후 입금까지 (일)<input type="number" min="0" max="14" step="1" required className={FINANCE_INPUT} value={delay} onChange={(e) => setDelay(e.target.value)} /></label>
          <label className="flex min-w-0 flex-col gap-2 text-caption text-ink-sub">매출 중 입금 반영 비율 (%)<input type="number" min="0" max="100" step="0.01" required className={FINANCE_INPUT} value={rate} onChange={(e) => setRate(e.target.value)} /></label>
        </div>}
        <p className="mt-2 text-caption text-ink-sub">{includeForecast ? '입금일·휴일·수수료를 고려해 직접 정한 가정이에요. 저장된 매출 예측이 없는 날은 0원으로 채우지 않아요.' : '입금일과 금액이 정해진 정산, 등록한 지출만 계산해요.'}</p>
      </details>}
      {error && <InlineError>{error}</InlineError>}
      <button type="submit" className={FINANCE_PRIMARY}>{expenseDate ? '이 지출 일정으로 계산하기' : `앞으로 ${input.days}일 자금 계산하기`}</button>
    </form>
  </div>
}

export function FinanceFundingLinks() {
  const [purpose, setPurpose] = useState('OPERATING')
  return <section className="flex flex-col gap-3 pb-5">
      <label className="flex flex-col gap-2 text-caption text-ink-sub">필요한 자금의 용도<select className={FINANCE_INPUT} value={purpose} onChange={(e) => setPurpose(e.target.value)}><option value="OPERATING">월세·인건비·원재료 등 운영자금</option><option value="INTERIOR">매장 수리·인테리어</option><option value="REFINANCE">기존 대출 갈아타기</option></select></label>
      {FUNDING_LINKS.filter((link) => link.purpose === 'ALL' || purpose === 'OPERATING').map((link) => <a key={link.url} href={link.url} target="_blank" rel="noopener noreferrer" referrerPolicy="no-referrer" className="flex items-center justify-between gap-3 rounded-card bg-surface-muted p-4 transition hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-woori-blue"><span><strong className="text-label text-ink">{link.label}</strong><span className="mt-1 block text-caption text-ink-sub">{link.description}</span></span><ExternalLink size={17} className="shrink-0 text-woori-deep" /><span className="sr-only">새 창</span></a>)}
      <p className="text-caption text-ink-sub">접수 일정·지원 대상·심사 조건은 각 기관에서 확인해 주세요. 계산된 부족액이 곧 대출 신청 금액을 뜻하지는 않아요.</p>
    </section>
}

function addDays(value, days) {
  const date = new Date(`${value}T00:00:00Z`)
  date.setUTCDate(date.getUTCDate() + days)
  return date.toISOString().slice(0, 10)
}

export function FundsPlanDetails({ data }) {
  if (!data) return null
  return <details className="text-caption text-ink-sub"><summary className="min-h-11 cursor-pointer content-center font-bold text-woori-deep">날짜별 내역·계산 기준</summary><ul className="mb-3 list-disc space-y-2 pl-4">{data.notices.map((notice) => <li key={notice}>{notice}</li>)}</ul><ul className="flex flex-col gap-2">{data.calendar.map((day) => <li key={day.date} className="flex flex-wrap justify-between gap-2 border-t border-line py-2"><span>{formatCalendarDate(day.date)}</span><span>입금 {formatCashflowAmount(day.settlement)} · 예상 입금 {formatCashflowAmount(day.estimatedReceipt)} · 지출 {formatCashflowAmount(day.expense)}</span><strong className="w-full text-right text-ink">잔액 {formatCashflowAmount(day.balance)}</strong></li>)}</ul></details>
}
