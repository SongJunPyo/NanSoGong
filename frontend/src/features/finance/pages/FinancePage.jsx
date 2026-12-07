import { useEffect, useRef, useState } from 'react'
import { Link, useLocation, useSearchParams } from 'react-router-dom'
import { ChevronRight, Info } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Sheet } from '@/components/ui/sheet'
import { InlineError } from '@/components/ui/inline-error'
import { formatCalendarDate, formatCashflowAmount, todayDateKey } from '@/utils/format'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import FinanceTabs from '../components/FinanceTabs'
import FinanceCashflowCalendar from '../components/FinanceCashflowCalendar'
import FinanceGuideSheet from '../components/FinanceGuideSheet'
import FinanceAccountsSheet from '../components/FinanceAccountsSheet'
import FinanceGuidanceSheet, { FinanceFundingLinks } from '../components/FinanceGuidanceSheet'
import FinanceReserveSheet from '../components/FinanceReserveSheet'
import { useFinanceFundsPlan } from '../queries'
import { FINANCE_ACTION, FUNDS_INPUT } from '../fundsPlanModel'
import FinanceDemoContent from '../components/FinanceDemoContent'

const ACTION = FINANCE_ACTION
const SUMMARY_CARD = 'flex min-h-[96px] min-w-0 flex-col gap-2 rounded-card bg-surface-muted p-4 [overflow-wrap:anywhere]'
const SUMMARY_ACTION = `${ACTION} max-w-full min-h-8! flex-wrap text-left gap-0.5 px-0 text-caption [&>svg]:shrink-0`
const VALUE = 'num break-words text-[clamp(16px,4.3vw,22px)] font-bold leading-tight text-ink sm:text-[24px] lg:text-[26px]'

export default function FinancePage() {
  const [params] = useSearchParams()
  const calendarOnly = useLocation().pathname === '/finance/funds/calendar'
  const Content = !calendarOnly && params.get('view') === 'records' ? FinanceContent : FinanceDemoContent
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  const [today, setToday] = useState(todayDateKey)
  useEffect(() => { const timer = setInterval(() => setToday(todayDateKey()), 30000); return () => clearInterval(timer) }, [])
  return <Screen title={calendarOnly ? '자금 흐름 캘린더' : '금융'} back={calendarOnly} backTo="/finance/funds" tab wide compact>
    {!calendarOnly && <FinanceTabs />}
    {memberId && storeId ? <Content key={`${memberId}:${epoch}:${storeId}:${today}:${params.get('view')}`} today={today} calendarOnly={calendarOnly} /> : <div className="rounded-card bg-surface-muted p-5"><p>자금 화면을 볼 매장을 먼저 선택해 주세요.</p><Link to="/" className={FINANCE_ACTION}>홈에서 매장 선택</Link></div>}
  </Screen>
}

export function FinanceContent({ today }) {
  const [input, setInput] = useState(FUNDS_INPUT)
  const query = useFinanceFundsPlan(input, today)
  // 달력은 오늘부터 30일 계획을 유지한다. 같은 조건은 Query 캐시를 공유한다.
  const calendarQuery = useFinanceFundsPlan({ ...input, days: 30 }, today)
  const data = query.isError ? null : query.data
  const calendarData = calendarQuery.isError ? null : calendarQuery.data
  const [guide, setGuide] = useState(null)
  const [expenseDate, setExpenseDate] = useState(null)
  const guideTrigger = useRef(null)
  const openGuide = (next) => { guideTrigger.current = document.activeElement; setExpenseDate(null); setGuide(next) }
  const openExpenses = (date) => { guideTrigger.current = document.activeElement; setExpenseDate(date); setGuide('guidance') }
  const closeGuide = () => { setGuide(null); requestAnimationFrame(() => { if (guideTrigger.current?.isConnected) guideTrigger.current.focus({ preventScroll: true }) }) }
  const apply = (next) => { setInput(next); closeGuide() }
  const receipt = (amount, count) => query.isPending ? '…' : !data ? '확인 불가' : count ? formatCashflowAmount(amount) : data.settlements.missingScheduleCount ? '입금일 확인 필요' : '예정 내역 없음'


  return <div className="flex min-w-0 flex-col gap-5 sm:gap-6">
    <div className="flex flex-wrap items-baseline justify-between gap-x-3 gap-y-1"><h2 className="text-h1 font-bold text-ink">저장된 자금 기록</h2><Link to="/finance/funds" className={`${SUMMARY_ACTION} shrink-0`}>자금현황 보기<ChevronRight size={14} aria-hidden="true" /></Link></div>
    {query.isError && <div className="rounded-card bg-danger-bg p-4"><InlineError>{query.error.message}</InlineError><button type="button" className={FINANCE_ACTION} disabled={query.isFetching} onClick={() => query.refetch()}>자금 안내 다시 조회</button></div>}
    <div className="grid grid-cols-2 gap-3">
      <section aria-label="현재 잔액" className={SUMMARY_CARD}>
        <h3 className="text-caption text-ink-sub">{input.openingBalance == null ? '현재 잔액' : '입력한 잔액'}</h3>
        <p className={VALUE}>{input.openingBalance == null ? '미입력' : formatCashflowAmount(input.openingBalance)}</p>
        <button type="button" className={`${SUMMARY_ACTION} self-start`} onClick={() => openGuide('guidance')}>잔액 입력·수정<ChevronRight size={14} aria-hidden="true" /></button>
      </section>
      <section aria-labelledby="funds-week-title" className={SUMMARY_CARD}>
        <h3 id="funds-week-title" className="text-caption text-ink-sub">이번 주 입금 예정</h3>
        <p className={VALUE}>{receipt(data?.settlements.weekAmount, data?.settlements.weekCount)}</p>
        <button type="button" className={`${SUMMARY_ACTION} self-start`} onClick={() => openGuide('settlements')}>입금 내역<ChevronRight size={14} aria-hidden="true" /></button>
      </section>
    </div>
    <button type="button" className={`${SUMMARY_ACTION} -mt-3 self-end`} onClick={() => openGuide('account')}>정산 계좌 관리<ChevronRight size={14} aria-hidden="true" /></button>
    {data?.includedAccounts === 0 && <div role="status" className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-warning/20 bg-warning-bg px-4 py-3"><p className="flex min-w-0 flex-1 items-start gap-2 text-caption text-ink"><Info size={17} aria-hidden="true" className="mt-0.5 shrink-0 text-warning" /><span>자금 흐름 캘린더를 확인하려면 계좌를 선택해 주세요.</span></p><button type="button" className={`${ACTION} shrink-0 bg-white`} onClick={() => openGuide('account')}>계좌 선택<ChevronRight size={15} aria-hidden="true" /></button></div>}

    <div className="grid min-w-0 items-start gap-4 lg:grid-cols-[minmax(0,2fr)_minmax(220px,1fr)]">
      <FinanceCashflowCalendar today={today} plannedDays={calendarData?.calendar ?? []} planThrough={calendarData?.through} planPending={calendarQuery.isPending} planError={calendarQuery.error} onRetryPlan={() => calendarQuery.refetch()} onEditExpenses={openExpenses} />
      <aside aria-labelledby="funds-guide-title" className="min-w-0 rounded-card border border-line bg-white p-4 sm:p-5">
        <h2 id="funds-guide-title" className="text-h2 font-bold text-ink">필요할 때 보는 금융 안내</h2>
        <p className="mt-1 text-caption leading-relaxed text-ink-sub">세금 적립·정책자금·사업자 카드 혜택</p>
        <div className="mt-4 flex flex-col gap-2">{[
          { key: 'support', label: '정책자금·대출 안내', description: '운영에 필요한 자금 안내를 확인해요.' },
          { key: 'reserve', label: '세금 예비 자금·파킹통장', description: '미리 준비할 자금과 보관 방법을 살펴봐요.' },
          { key: 'card', label: '사업자 카드 혜택', description: '카드별 혜택과 이용 조건을 비교해요.' },
        ].map((item) => <button key={item.key} type="button" className="flex min-h-11 cursor-pointer items-start justify-between gap-2 rounded-xl bg-surface-muted p-3 text-left transition-colors hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-woori-blue" onClick={() => openGuide(item.key)}><span className="min-w-0"><span className="block text-caption font-bold text-woori-deep">{item.label}</span><span className="mt-1 block text-[11px] leading-relaxed text-ink-sub">{item.description}</span></span><ChevronRight size={15} aria-hidden="true" className="mt-0.5 shrink-0 text-woori-deep" /></button>)}</div>
      </aside>
    </div>

    <FinanceGuideSheet guide={guide} onClose={closeGuide} />
    <FinanceAccountsSheet open={guide === 'account'} onClose={closeGuide} />
    <FinanceGuidanceSheet open={guide === 'guidance'} onClose={closeGuide} data={data} input={input} onApply={apply} expenseDate={expenseDate} />
    <FinanceReserveSheet open={guide === 'reserve'} onClose={closeGuide} data={data} input={input} onApply={apply} />
    <Sheet open={guide === 'support'} onOpenChange={(open) => { if (!open) closeGuide() }} title="정책자금·대출 안내" description="필요한 자금의 용도에 맞는 공식 안내를 확인해요."><FinanceFundingLinks /></Sheet>
    <Sheet open={guide === 'settlements'} onOpenChange={(open) => { if (!open) closeGuide() }} title="입금 예정 내역" description="입금일과 예정액이 등록된 미입금 정산이에요.">
      <div className="flex flex-col gap-3 pb-5">{data?.settlements.entries.length ? data.settlements.entries.map((row) => <div key={`${row.date}:${row.channel}`} className="flex flex-wrap items-center justify-between gap-2 rounded-card bg-surface-muted p-4"><div><p className="text-caption text-ink-sub">{formatCalendarDate(row.date)} · {row.count}건{row.date < data.asOfDate ? ' · 입금일 확인 필요' : ''}</p><p className="mt-1 text-label font-bold text-ink">{row.channel}</p></div><p className="num text-label font-bold text-woori-deep">{formatCashflowAmount(row.amount)}</p></div>) : <p className="text-label text-ink-sub">아직 확인된 입금 예정 내역이 없어요.</p>}{data?.settlements.missingScheduleCount > 0 && <p className="text-caption text-ink-sub">입금일·금액이 정해지지 않은 결제 {data.settlements.missingScheduleCount}건은 포함되지 않았어요.</p>}</div>
    </Sheet>
  </div>
}
