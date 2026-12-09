import { useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { ArrowDownLeft, ArrowUpRight, Building2, CalendarDays, ChevronRight, CreditCard, Landmark, Plus } from 'lucide-react'
import { Sheet } from '@/components/ui/sheet'
import { InlineError } from '@/components/ui/inline-error'
import { formatCalendarDate, formatCashflowAmount } from '@/utils/format'
import { cashflowConnectionNotice, cashflowDayKnown, cashflowDayLabel } from '@/utils/cashflow'
import SalesCashflowTransactions from '@/features/sales/components/SalesCashflowTransactions'
import { FINANCE_ACTION, FUNDS_INPUT } from '../fundsPlanModel'
import { FINANCE_DEMO_ACCOUNTS, financeDemoEntryLabel, financeDemoTotals, financeMergeEntries, financePlanEntries, financeWeekEntries } from '../financeDemo'
import { financeOriginNotice } from '../financeOrigin'
import { useFinanceCalendar, useFinanceFundsPlan } from '../queries'
import FinanceCalendarGrid, { FinanceCalendarMonthPicker } from './FinanceCalendarGrid'
import FinanceDemoEntryForm from './FinanceDemoEntryForm'
import useFinanceDemoSession from '../useFinanceDemoSession'
import FinanceGuideSheet from './FinanceGuideSheet'
import FinancePersonalizedNotice from './FinancePersonalizedNotice'
import { FinanceFundingLinks } from './FinanceGuidanceSheet'

const BOX = 'min-w-0 rounded-card bg-surface-muted p-4'
// 오늘부터 30일 자금 계획. 잔액은 서버에 보내지 않고 화면의 예시 잔액으로 더하고 뺀다
const PLAN_INPUT = { ...FUNDS_INPUT, days: 30 }

function DemoEntryRow({ entry, today, onEdit }) {
  const incoming = entry.direction === 'IN'
  const Icon = incoming ? ArrowDownLeft : ArrowUpRight
  return <li className="flex min-w-0 items-center gap-2.5 border-b border-line py-3 last:border-0">
    <span aria-hidden="true" className={`grid size-8 shrink-0 place-items-center rounded-xl ${incoming ? 'bg-woori-tint text-woori-blue' : 'bg-danger-bg text-danger'}`}><Icon size={16} /></span>
    <div className="min-w-0 flex-1"><p className="truncate text-[13px] font-semibold text-ink">{entry.name}</p><p className="mt-0.5 text-[10px] text-ink-sub">{formatCalendarDate(entry.date)} · {financeDemoEntryLabel(entry)}</p></div>
    <div className="shrink-0 text-right"><p className={`num text-[13px] font-bold ${incoming ? 'text-woori-blue' : 'text-danger'}`}>{formatCashflowAmount(incoming ? entry.amount : -entry.amount, true)}</p>{onEdit && entry.date >= today && <button type="button" aria-label={`${entry.name} 일정 수정`} className="min-h-8 cursor-pointer rounded-md px-1 text-[11px] font-semibold text-woori-deep focus-visible:outline-2 focus-visible:outline-woori-blue" onClick={() => onEdit(entry)}>수정<ChevronRight className="ml-0.5 inline" size={11} aria-hidden="true" /></button>}</div>
  </li>
}

const recordDayOf = (records, date) => records.data?.days?.find((day) => day.date === date) ?? { date }
const recordLabel = (records, day) => records.isPending ? '입출금 기록을 불러오는 중' : records.isError ? '입출금 기록을 불러오지 못함' : cashflowDayLabel(day, records.data)

/**
 * 지난 날짜는 저장된 입출금 기록(계좌 선택과 무관), 오늘부터 30일은 자금 계획의 예정 일정. 캘린더 화면에서만 입출금 기록을 조회한다.
 * 예정은 선택한 예시 계좌의 일정만 센다.
 */
function FundsCalendar({ month, today, selected, through, entries, plan, accountsSelected, onMonth, onSelect }) {
  const records = useFinanceCalendar(month)
  const connectionNotice = records.data ? cashflowConnectionNotice(records.data.connections ?? []) : ''
  const entryForDate = (date) => {
    if (date < today) {
      const day = recordDayOf(records, date)
      return cashflowDayKnown(day) ? { kind: 'RECORD', inAmount: day.inAmount, outAmount: day.outAmount } : { kind: 'UNKNOWN' }
    }
    if (!accountsSelected || plan.status !== 'success' || date > through) return { kind: 'UNKNOWN' }
    const totals = financeDemoTotals(entries.filter((entry) => entry.date === date))
    return { kind: 'PLAN', inAmount: totals.IN, outAmount: totals.OUT, incomplete: false }
  }
  const labelForDate = (date, entry) => {
    if (entry.kind !== 'UNKNOWN') return `${entry.kind === 'RECORD' ? '저장된 입출금' : '예정'}: 입금 ${formatCashflowAmount(entry.inAmount)}, 출금 ${formatCashflowAmount(entry.outAmount)}`
    if (date < today) return recordLabel(records, recordDayOf(records, date))
    if (!accountsSelected) return '선택한 계좌 없음'
    return plan.isPending ? '예정 일정을 불러오는 중' : plan.isError ? '예정 일정을 불러오지 못함' : '30일 이후 예정은 계산하지 않아요'
  }
  return <>
    <FinanceCalendarMonthPicker month={month} onChange={onMonth} showTitle={false} />
    {records.isError && <div className="flex flex-wrap items-center gap-2"><InlineError>지난 날짜 입출금: {records.error.message}</InlineError><button type="button" className={`${FINANCE_ACTION} min-h-8! px-0`} disabled={records.isFetching} onClick={() => records.refetch()}>다시 조회</button></div>}
    {connectionNotice && <p role="status" className="text-caption text-warning">{connectionNotice}</p>}
    <FinanceCalendarGrid month={month} today={today} selected={selected} entryForDate={entryForDate} labelForDate={labelForDate} onSelect={(_, date) => onSelect(date)} />
  </>
}

/** 지난 날짜 상세. 열려 있는 동안 캘린더와 같은 월 조회(캐시 공유)를 읽어 늦게 도착한 기록도 반영한다 */
function PastDayDetail({ date }) {
  const records = useFinanceCalendar(date.slice(0, 7))
  const day = recordDayOf(records, date)
  const amount = (value) => cashflowDayKnown(day) ? formatCashflowAmount(value) : '—'
  const status = cashflowDayKnown(day) ? '' : recordLabel(records, day)
  return <div className="flex flex-col gap-3 pb-4">
    <dl className="grid grid-cols-2 gap-2 rounded-xl bg-surface-muted p-3"><div><dt className="text-caption text-ink-sub">입금 내역</dt><dd className="num mt-1 text-label font-bold text-woori-blue">{amount(day.inAmount)}</dd></div><div><dt className="text-caption text-ink-sub">출금 내역</dt><dd className="num mt-1 text-label font-bold text-danger">{amount(day.outAmount)}</dd></div></dl>
    {status && <p className="text-caption text-ink-sub">{status}</p>}
    {records.data && <p className="text-caption text-ink-sub">{financeOriginNotice(records.data.origin)}</p>}
    <SalesCashflowTransactions date={date} />
  </div>
}

/** 계좌 잔액만 예시이고 입출금 예정은 서버 자금 계획(POS 결제 정산 · 등록 비용)과 직접 추가한 일정이다. 자금현황과 캘린더는 같은 범위의 임시 상태를 공유한다. */
export default function FinanceDemoContent({ today, calendarOnly = false }) {
  const { month, selected, includedIds, overrides, notice, update, saveEntry, removeEntry } = useFinanceDemoSession(today)
  const planQuery = useFinanceFundsPlan(PLAN_INPUT, today)
  const plan = planQuery.data ? financePlanEntries(planQuery.data, today) : null
  const [panel, setPanel] = useState(null)
  const trigger = useRef(null)
  const setMonth = (value) => update('month', value)
  const setSelected = (value) => update('selected', value)
  const setIncludedIds = (value) => update('includedIds', value)
  const accounts = FINANCE_DEMO_ACCOUNTS.filter((account) => includedIds.includes(account.id))
  const balance = accounts.reduce((sum, account) => sum + account.balance, 0)
  const entries = plan ? financeMergeEntries(plan.entries, overrides, includedIds) : []
  const weekEntries = financeWeekEntries(entries, today)
  const weekTotals = financeDemoTotals(weekEntries)
  const dayEntries = panel?.kind === 'day' ? entries.filter((entry) => entry.date === panel.date) : []
  const dayTotals = financeDemoTotals(dayEntries)
  const amountLabel = (value) => !accounts.length ? '—' : planQuery.isPending ? '…' : plan ? formatCashflowAmount(value) : '확인 불가'
  const open = (next) => { if (panel == null) trigger.current = document.activeElement; setPanel(next) }
  const close = () => { setPanel(null); requestAnimationFrame(() => { if (trigger.current?.isConnected) trigger.current.focus({ preventScroll: true }) }) }
  const edit = (entry) => open({ kind: 'entry', entry, date: entry.date })
  const add = (date = today) => open({ kind: 'entry', date })
  const save = (entry) => { saveEntry(entry); close() }
  const remove = () => { removeEntry(panel.entry.id); close() }
  const listEntries = panel?.kind === 'week' ? weekEntries.filter((entry) => entry.direction === panel.direction) : []
  const title = panel?.kind === 'accounts' ? '계좌 보기' : panel?.kind === 'entry' ? panel.entry ? '예정 일정 수정' : '예정 일정 추가' : panel?.kind === 'day' ? `${formatCalendarDate(panel.date)} 자금 내역` : panel?.kind === 'week' ? `이번 주 ${panel.direction === 'IN' ? '입금' : '출금'} 예정` : panel?.kind === 'support' ? '정책자금·대출 안내' : '자금 내역'
  // 자금 계획을 받기 전에는 추가한 일정을 보여 줄 곳이 없어 막는다
  const addDisabled = !accounts.length || !plan
  const pastDay = panel?.kind === 'day' && panel.date < today
  const beyondPlan = panel?.kind === 'day' && planQuery.data != null && panel.date > planQuery.data.through

  return <div className="flex min-w-0 flex-col gap-5">
    <header><div className="flex items-center justify-between gap-2"><div className="flex min-w-0 items-center gap-2"><h2 id="demo-funds-page-title" className="text-h1 font-bold text-ink">{calendarOnly ? '자금 흐름 캘린더' : '자금현황'}</h2><span className="shrink-0 rounded-md bg-woori-tint px-1.5 py-0.5 text-[10px] font-bold text-woori-deep">데모</span></div>{calendarOnly ? <button type="button" disabled={addDisabled} className={`${FINANCE_ACTION} shrink-0 px-0`} onClick={() => add()}><Plus size={14} aria-hidden="true" />일정 추가</button> : <Link to="/finance/funds/calendar" aria-label="자금 흐름 캘린더 보기" className="grid size-11 shrink-0 place-items-center rounded-xl bg-surface-muted text-woori-deep hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-woori-blue"><CalendarDays size={22} aria-hidden="true" /></Link>}</div></header>
    {planQuery.isError && <div className="rounded-card bg-danger-bg p-4"><InlineError>{planQuery.error.message}</InlineError><button type="button" className={FINANCE_ACTION} disabled={planQuery.isFetching} onClick={() => planQuery.refetch()}>입출금 예정 다시 조회</button></div>}
    {!calendarOnly && <>
    <section aria-label="데모 계좌 잔액" className="rounded-card bg-woori-tint p-4">
      <div className="flex items-center justify-between gap-2"><h3 className="text-caption font-semibold text-ink-sub">계좌 잔액</h3><button type="button" className={`${FINANCE_ACTION} min-h-8! px-0 text-[11px]`} onClick={() => open({ kind: 'accounts' })}>계좌 보기<ChevronRight size={13} aria-hidden="true" /></button></div>
      <p className="num mt-1 text-[28px] font-bold leading-tight tracking-tight text-ink">{accounts.length ? formatCashflowAmount(balance) : '계좌를 선택해 주세요'}</p>
      <p className="mt-3 flex items-center gap-1 text-[11px] text-ink-sub"><Building2 size={13} aria-hidden="true" />{accounts.length ? accounts.map((account) => account.bank).join(' · ') : '계좌 보기에서 표시할 계좌를 선택해 주세요'}</p>
      <p className="mt-1 text-[11px] text-ink-sub">잔액은 예시예요. 입출금 예정은 매장의 POS 결제 정산과 등록한 비용으로 계산해요.</p>
    </section>
    <div className="grid grid-cols-2 gap-3">
      {[{ direction: 'IN', title: '이번 주 입금 예정', color: 'text-woori-blue', Icon: ArrowDownLeft }, { direction: 'OUT', title: '이번 주 출금 예정', color: 'text-danger', Icon: ArrowUpRight }].map(({ direction, title: label, color, Icon }) => <button key={direction} type="button" className={`${BOX} cursor-pointer text-left focus-visible:outline-2 focus-visible:outline-woori-blue`} onClick={() => open({ kind: 'week', direction })}><span className="flex items-center justify-between gap-1 text-[11px] text-ink-sub">{label}<Icon size={14} className={color} aria-hidden="true" /></span><strong className={`num mt-2 block text-[19px] font-bold tracking-tight ${color}`}>{amountLabel(weekTotals[direction])}</strong></button>)}
    </div>
    {plan?.undated > 0 && <p className="-mt-2 text-[11px] text-ink-sub">결제일이 정해지지 않은 비용 {plan.undated}건은 출금 예정에서 빠졌어요.</p>}
    {plan?.overdue.count > 0 && <p className="-mt-2 text-[11px] text-ink-sub">입금 예정일이 지난 정산 {plan.overdue.count}건({formatCashflowAmount(plan.overdue.amount)})은 입금일 확인 전이라 예상 잔액에 넣지 않았어요.</p>}
    </>}
    {calendarOnly && <section aria-labelledby="demo-funds-page-title" className="flex min-w-0 flex-col gap-3 rounded-card border border-line bg-white p-3">
      <FundsCalendar month={month} today={today} selected={selected} through={planQuery.data?.through} entries={entries} plan={planQuery} accountsSelected={accounts.length > 0}
        onMonth={setMonth} onSelect={(date) => { setSelected(date); open({ kind: 'day', date }) }} />
    </section>}
    {!calendarOnly && <>
    {accounts.length > 0 && plan && <FinancePersonalizedNotice today={today} balance={balance} entries={entries} onOpen={open} />}
    <section className="rounded-card border border-line p-4"><h3 className="mb-1 text-label font-bold text-ink">필요할 때 보는 금융 안내</h3><button type="button" className={`${FINANCE_ACTION} w-full justify-between px-0`} onClick={() => open({ kind: 'support' })}><span className="flex items-center gap-2"><Landmark size={16} aria-hidden="true" />정책자금·대출 안내</span><ChevronRight size={14} aria-hidden="true" /></button><button type="button" className={`${FINANCE_ACTION} w-full justify-between border-t border-line px-0`} onClick={() => open({ kind: 'card' })}><span className="flex items-center gap-2"><CreditCard size={16} aria-hidden="true" />사업자 카드 혜택</span><ChevronRight size={14} aria-hidden="true" /></button></section>
    </>}
    <p role="status" aria-live="polite" className="text-[11px] text-woori-deep">{notice}</p>

    <FinanceGuideSheet guide={panel?.kind} onClose={close} />
    <Sheet open={Boolean(panel && panel.kind !== 'card')} onOpenChange={(value) => { if (!value) close() }} title={title} description={panel?.kind === 'entry' ? '화면에서만 바뀌고 매장 기록은 그대로예요. 새로고침하면 초기화돼요.' : undefined}>
      {panel?.kind === 'accounts' && <div className="flex flex-col gap-3 pb-4">{FINANCE_DEMO_ACCOUNTS.map((account) => <label key={account.id} className={`${BOX} flex cursor-pointer items-center gap-3`}><input type="checkbox" checked={includedIds.includes(account.id)} onChange={(event) => setIncludedIds((current) => event.target.checked ? [...current, account.id] : current.filter((id) => id !== account.id))} className="size-4 shrink-0 accent-woori-blue" /><span className="min-w-0 flex-1"><strong className="block text-label text-ink">{account.name}</strong><span className="block text-[11px] text-ink-sub">{account.bank} · {account.mask}</span><span className="num mt-2 block text-body font-bold text-ink">{formatCashflowAmount(account.balance)}</span></span></label>)}</div>}
      {panel?.kind === 'entry' && <FinanceDemoEntryForm key={panel.entry?.id ?? `new-${panel.date}`} today={today} defaultDate={panel.date} entry={panel.entry} accounts={accounts} onSave={save} onCancel={close} onRemove={panel.entry && overrides[panel.entry.id] ? remove : null} />}
      {pastDay && <PastDayDetail date={panel.date} />}
      {panel?.kind === 'day' && beyondPlan && <p className="pb-5 text-caption text-ink-sub">30일 이후 예정은 아직 계산하지 않아요.</p>}
      {panel?.kind === 'day' && !pastDay && !beyondPlan && <div className="pb-4"><dl className="grid grid-cols-2 gap-2 rounded-xl bg-surface-muted p-3"><div><dt className="text-caption text-ink-sub">입금 예정</dt><dd className="num mt-1 text-label font-bold text-woori-blue">{amountLabel(dayTotals.IN)}</dd></div><div><dt className="text-caption text-ink-sub">출금 예정</dt><dd className="num mt-1 text-label font-bold text-danger">{amountLabel(dayTotals.OUT)}</dd></div></dl><ul>{dayEntries.map((entry) => <DemoEntryRow key={entry.id} entry={entry} today={today} onEdit={edit} />)}</ul>{!dayEntries.length && <p className="py-5 text-caption text-ink-sub">{accounts.length ? '이 날짜에는 예정 일정이 없어요.' : '선택한 계좌가 없어요.'}</p>}<button type="button" disabled={addDisabled} className={`${FINANCE_ACTION} mt-2 w-full justify-center bg-woori-tint`} onClick={() => add(panel.date)}><Plus size={14} aria-hidden="true" />예정 일정 추가</button></div>}
      {panel?.kind === 'week' && <div className="pb-4"><ul>{listEntries.map((entry) => <DemoEntryRow key={entry.id} entry={entry} today={today} onEdit={edit} />)}</ul>{!listEntries.length && <p className="py-4 text-caption text-ink-sub">{accounts.length ? '이번 주에는 예정 일정이 없어요.' : '선택한 계좌가 없어요.'}</p>}</div>}
      {panel?.kind === 'support' && <div className="pb-4"><FinanceFundingLinks /></div>}
    </Sheet>
  </div>
}
