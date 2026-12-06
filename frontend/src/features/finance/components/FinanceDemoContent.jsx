import { useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { ArrowDownLeft, ArrowUpRight, Building2, CalendarDays, ChevronRight, CreditCard, Landmark, Plus } from 'lucide-react'
import { Sheet } from '@/components/ui/sheet'
import { formatCalendarDate, formatCashflowAmount } from '@/utils/format'
import { FINANCE_ACTION } from '../fundsPlanModel'
import { FINANCE_DEMO_ACCOUNTS, financeDemoAddDays, financeDemoEntryLabel, financeDemoMonthEntries, financeDemoTotals, financeDemoWeekEntries } from '../financeDemo'
import FinanceCalendarGrid, { FinanceCalendarMonthPicker } from './FinanceCalendarGrid'
import FinanceDemoEntryForm from './FinanceDemoEntryForm'
import useFinanceDemoSession from '../useFinanceDemoSession'
import FinanceGuideSheet from './FinanceGuideSheet'
import { FinanceFundingLinks } from './FinanceGuidanceSheet'

const BOX = 'min-w-0 rounded-card bg-surface-muted p-4'
const SOURCE_NOTE = 'CODEF·마이데이터 연동을 가정한 데모예요.'
const totalLabel = (value, available) => available ? formatCashflowAmount(value) : '—'

function DemoEntryRow({ entry, today, onEdit }) {
  const incoming = entry.direction === 'IN'
  const Icon = incoming ? ArrowDownLeft : ArrowUpRight
  return <li className="flex min-w-0 items-center gap-2.5 border-b border-line py-3 last:border-0">
    <span aria-hidden="true" className={`grid size-8 shrink-0 place-items-center rounded-xl ${incoming ? 'bg-woori-tint text-woori-blue' : 'bg-danger-bg text-danger'}`}><Icon size={16} /></span>
    <div className="min-w-0 flex-1"><p className="truncate text-[13px] font-semibold text-ink">{entry.name}</p><p className="mt-0.5 text-[10px] text-ink-sub">{formatCalendarDate(entry.date)} · {financeDemoEntryLabel(entry, today)}</p></div>
    <div className="shrink-0 text-right"><p className={`num text-[13px] font-bold ${incoming ? 'text-woori-blue' : 'text-danger'}`}>{formatCashflowAmount(incoming ? entry.amount : -entry.amount, true)}</p>{onEdit && entry.date >= today && <button type="button" aria-label={`${entry.name} 일정 수정`} className="min-h-8 cursor-pointer rounded-md px-1 text-[11px] font-semibold text-woori-deep focus-visible:outline-2 focus-visible:outline-woori-blue" onClick={() => onEdit(entry)}>수정<ChevronRight className="ml-0.5 inline" size={11} aria-hidden="true" /></button>}</div>
  </li>
}

/** 실제 금융 요청 없이 동작하는 목업. 자금현황과 캘린더는 같은 범위의 임시 상태를 공유한다. */
export default function FinanceDemoContent({ today, calendarOnly = false }) {
  const { month, selected, includedIds, overrides, notice, update, saveEntry, removeEntry } = useFinanceDemoSession(today)
  const [panel, setPanel] = useState(null)
  const trigger = useRef(null)
  const setMonth = (value) => update('month', value)
  const setSelected = (value) => update('selected', value)
  const setIncludedIds = (value) => update('includedIds', value)
  const accounts = FINANCE_DEMO_ACCOUNTS.filter((account) => includedIds.includes(account.id))
  const balance = accounts.reduce((sum, account) => sum + account.balance, 0)
  const monthEntries = financeDemoMonthEntries(month, overrides).filter((entry) => includedIds.includes(entry.accountId))
  const weekEntries = financeDemoWeekEntries(today, overrides, includedIds)
  const weekTotals = financeDemoTotals(weekEntries)
  const through = financeDemoAddDays(today, 29)
  const upcoming = [...new Set([today.slice(0, 7), through.slice(0, 7)])].flatMap((key) => financeDemoMonthEntries(key, overrides))
    .filter((entry) => entry.direction === 'OUT' && entry.date >= today && entry.date <= through && includedIds.includes(entry.accountId))
  const dayEntries = panel?.kind === 'day' ? financeDemoMonthEntries(panel.date.slice(0, 7), overrides).filter((entry) => entry.date === panel.date && includedIds.includes(entry.accountId)) : []
  const dayTotals = financeDemoTotals(dayEntries)
  const open = (next) => { if (panel == null) trigger.current = document.activeElement; setPanel(next) }
  const close = () => { setPanel(null); requestAnimationFrame(() => { if (trigger.current?.isConnected) trigger.current.focus({ preventScroll: true }) }) }
  const edit = (entry) => open({ kind: 'entry', entry, date: entry.date })
  const add = (date = today) => open({ kind: 'entry', date })
  const save = (entry) => { saveEntry(entry); close() }
  const remove = () => { removeEntry(panel.entry.id); close() }
  const entryForDate = (date) => {
    const totals = financeDemoTotals(monthEntries.filter((entry) => entry.date === date))
    return { kind: accounts.length ? date >= today ? 'PLAN' : 'RECORD' : 'UNKNOWN', inAmount: totals.IN, outAmount: totals.OUT, incomplete: false }
  }
  const listEntries = panel?.kind === 'week' ? weekEntries.filter((entry) => entry.direction === panel.direction) : upcoming
  const title = panel?.kind === 'accounts' ? '계좌 보기' : panel?.kind === 'entry' ? panel.entry ? '예정 일정 수정' : '예정 일정 추가' : panel?.kind === 'day' ? `${formatCalendarDate(panel.date)} 자금 내역` : panel?.kind === 'week' ? `이번 주 ${panel.direction === 'IN' ? '입금' : '출금'} 예정` : panel?.kind === 'support' ? '정책자금·대출 안내' : '다가오는 지출'
  const addDisabled = !accounts.length

  return <div className="flex min-w-0 flex-col gap-5">
    <header><div className="flex items-center justify-between gap-2"><div className="flex min-w-0 items-center gap-2"><h2 id="demo-funds-page-title" className="text-h1 font-bold text-ink">{calendarOnly ? '자금 흐름 캘린더' : '자금현황'}</h2><span className="shrink-0 rounded-md bg-woori-tint px-1.5 py-0.5 text-[10px] font-bold text-woori-deep">데모</span></div>{calendarOnly ? <button type="button" disabled={addDisabled} className={`${FINANCE_ACTION} shrink-0 px-0`} onClick={() => add()}><Plus size={14} aria-hidden="true" />일정 추가</button> : <Link to="/finance/funds/calendar" aria-label="자금 흐름 캘린더 보기" className="grid size-11 shrink-0 place-items-center rounded-xl bg-surface-muted text-woori-deep hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-woori-blue"><CalendarDays size={22} aria-hidden="true" /></Link>}</div><p className="mt-1 text-[11px] text-ink-sub">{SOURCE_NOTE}</p></header>
    {!calendarOnly && <>
    <section aria-label="데모 계좌 잔액" className="rounded-card bg-woori-tint p-4">
      <div className="flex items-center justify-between gap-2"><h3 className="text-caption font-semibold text-ink-sub">계좌 잔액</h3><button type="button" className={`${FINANCE_ACTION} min-h-8! px-0 text-[11px]`} onClick={() => open({ kind: 'accounts' })}>계좌 보기<ChevronRight size={13} aria-hidden="true" /></button></div>
      <p className="num mt-1 text-[28px] font-bold leading-tight tracking-tight text-ink">{accounts.length ? formatCashflowAmount(balance) : '계좌를 선택해 주세요'}</p>
      <p className="mt-3 flex items-center gap-1 text-[11px] text-ink-sub"><Building2 size={13} aria-hidden="true" />{accounts.length ? `${accounts.map((account) => account.bank).join(' · ')} / ${accounts.length}개 계좌 예시` : '계좌 보기에서 표시할 계좌를 선택해 주세요'}</p>
    </section>
    <div className="grid grid-cols-2 gap-3">
      {[{ direction: 'IN', title: '이번 주 입금 예정', color: 'text-woori-blue', Icon: ArrowDownLeft }, { direction: 'OUT', title: '이번 주 출금 예정', color: 'text-danger', Icon: ArrowUpRight }].map(({ direction, title: label, color, Icon }) => <button key={direction} type="button" className={`${BOX} cursor-pointer text-left focus-visible:outline-2 focus-visible:outline-woori-blue`} onClick={() => open({ kind: 'week', direction })}><span className="flex items-center justify-between gap-1 text-[11px] text-ink-sub">{label}<Icon size={14} className={color} aria-hidden="true" /></span><strong className={`num mt-2 block text-[19px] font-bold tracking-tight ${color}`}>{totalLabel(weekTotals[direction], accounts.length)}</strong></button>)}
    </div>
    </>}
    {calendarOnly && <section aria-labelledby="demo-funds-page-title" className="flex min-w-0 flex-col gap-3 rounded-card border border-line bg-white p-3">
      <FinanceCalendarMonthPicker month={month} onChange={setMonth} showTitle={false} />
      <FinanceCalendarGrid month={month} today={today} selected={selected} entryForDate={entryForDate} labelForDate={(date, entry) => entry.kind === 'UNKNOWN' ? '선택한 계좌 없음' : `예시 ${date >= today ? '예정' : '내역'}: 입금 ${formatCashflowAmount(entry.inAmount)}, 출금 ${formatCashflowAmount(entry.outAmount)}`} onSelect={(_, date) => { setSelected(date); open({ kind: 'day', date }) }} />
    </section>}
    {!calendarOnly && <>
    <section aria-labelledby="demo-upcoming-title">
      <div className="flex items-center justify-between gap-2"><h3 id="demo-upcoming-title" className="text-h2 font-bold text-ink">다가오는 지출</h3><button type="button" disabled={addDisabled} className={`${FINANCE_ACTION} px-0`} onClick={() => add()}><Plus size={14} aria-hidden="true" />일정 추가</button></div>
      <ul>{upcoming.slice(0, 3).map((entry) => <DemoEntryRow key={entry.id} entry={entry} today={today} onEdit={edit} />)}</ul>
      {!upcoming.length && <p className="py-4 text-caption text-ink-sub">{accounts.length ? '앞으로 30일 안에 예정된 예시 지출이 없어요.' : '선택한 계좌가 없어요.'}</p>}
      {upcoming.length > 3 && <button type="button" className={`${FINANCE_ACTION} w-full justify-center`} onClick={() => open({ kind: 'upcoming' })}>전체 지출 보기<ChevronRight size={14} aria-hidden="true" /></button>}
      <p className="text-[10px] leading-relaxed text-ink-sub">청구 정보와 반복 거래 추정 예시예요. 실제 금융 조회·이체는 하지 않아요.</p>
    </section>
    <section className="rounded-card border border-line p-4"><h3 className="mb-1 text-label font-bold text-ink">필요할 때 보는 금융 안내</h3><button type="button" className={`${FINANCE_ACTION} w-full justify-between px-0`} onClick={() => open({ kind: 'support' })}><span className="flex items-center gap-2"><Landmark size={16} aria-hidden="true" />정책자금·대출 안내</span><ChevronRight size={14} aria-hidden="true" /></button><button type="button" className={`${FINANCE_ACTION} w-full justify-between border-t border-line px-0`} onClick={() => open({ kind: 'card' })}><span className="flex items-center gap-2"><CreditCard size={16} aria-hidden="true" />사업자 카드 혜택</span><ChevronRight size={14} aria-hidden="true" /></button></section>
    </>}
    <p role="status" aria-live="polite" className="text-[11px] text-woori-deep">{notice}</p>

    <FinanceGuideSheet guide={panel?.kind} onClose={close} />
    <Sheet open={Boolean(panel && panel.kind !== 'card')} onOpenChange={(value) => { if (!value) close() }} title={title} description={panel?.kind === 'entry' ? '데모 일정만 변경돼요. 새로고침하면 초기화돼요.' : SOURCE_NOTE}>
      {panel?.kind === 'accounts' && <div className="flex flex-col gap-3 pb-4">{FINANCE_DEMO_ACCOUNTS.map((account) => <label key={account.id} className={`${BOX} flex cursor-pointer items-center gap-3`}><input type="checkbox" checked={includedIds.includes(account.id)} onChange={(event) => setIncludedIds((current) => event.target.checked ? [...current, account.id] : current.filter((id) => id !== account.id))} className="size-4 shrink-0 accent-woori-blue" /><span className="min-w-0 flex-1"><strong className="block text-label text-ink">{account.name}</strong><span className="block text-[11px] text-ink-sub">{account.bank} · {account.mask}</span><span className="num mt-2 block text-body font-bold text-ink">{formatCashflowAmount(account.balance)}</span></span></label>)}<p className="text-[11px] text-ink-sub">계좌와 잔액은 예시예요. 실제 계좌를 연결하지 않아요.</p></div>}
      {panel?.kind === 'entry' && <FinanceDemoEntryForm key={panel.entry?.id ?? `new-${panel.date}`} today={today} defaultDate={panel.date} entry={panel.entry} accounts={accounts} onSave={save} onCancel={close} onRemove={panel.entry && overrides[panel.entry.id] ? remove : null} />}
      {panel?.kind === 'day' && <div className="pb-4"><dl className="grid grid-cols-2 gap-2 rounded-xl bg-surface-muted p-3"><div><dt className="text-caption text-ink-sub">{panel.date >= today ? '입금 예정' : '입금 내역'}</dt><dd className="num mt-1 text-label font-bold text-woori-blue">{totalLabel(dayTotals.IN, accounts.length)}</dd></div><div><dt className="text-caption text-ink-sub">{panel.date >= today ? '출금 예정' : '출금 내역'}</dt><dd className="num mt-1 text-label font-bold text-danger">{totalLabel(dayTotals.OUT, accounts.length)}</dd></div></dl><ul>{dayEntries.map((entry) => <DemoEntryRow key={entry.id} entry={entry} today={today} onEdit={edit} />)}</ul>{!dayEntries.length && <p className="py-5 text-caption text-ink-sub">{accounts.length ? '이 날짜에는 예시 내역이 없어요.' : '선택한 계좌가 없어요.'}</p>}{panel.date >= today && <button type="button" disabled={addDisabled} className={`${FINANCE_ACTION} mt-2 w-full justify-center bg-woori-tint`} onClick={() => add(panel.date)}><Plus size={14} aria-hidden="true" />예정 일정 추가</button>}</div>}
      {['week', 'upcoming'].includes(panel?.kind) && <div className="pb-4"><ul>{listEntries.map((entry) => <DemoEntryRow key={entry.id} entry={entry} today={today} onEdit={edit} />)}</ul>{!listEntries.length && <p className="py-4 text-caption text-ink-sub">{accounts.length ? '이 기간에는 예시 일정이 없어요.' : '선택한 계좌가 없어요.'}</p>}</div>}
      {panel?.kind === 'support' && <div className="pb-4"><FinanceFundingLinks /></div>}
    </Sheet>
  </div>
}
