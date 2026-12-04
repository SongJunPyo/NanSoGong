import { useEffect, useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { ChevronRight, Info, Plus, RefreshCw, TrendingUp } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Sheet } from '@/components/ui/sheet'
import { InlineError } from '@/components/ui/inline-error'
import { Spinner } from '@/components/ui/loading'
import { formatCalendarDate, formatCashflowAmount, todayDateKey } from '@/utils/format'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import FinanceTabs from '../components/FinanceTabs'
import FinanceCashflowCalendar from '../components/FinanceCashflowCalendar'
import FinanceGuideSheet from '../components/FinanceGuideSheet'
import FinanceAccountsSheet from '../components/FinanceAccountsSheet'
import FinanceGuidanceSheet, { FinanceFundingLinks, FundsPlanDetails } from '../components/FinanceGuidanceSheet'
import FinanceReserveSheet from '../components/FinanceReserveSheet'
import { useFinanceFundsPlan } from '../queries'
import { FINANCE_ACTION, FUNDS_INPUT } from '../fundsPlanModel'

const ACTION = 'inline-flex min-h-11 cursor-pointer items-center justify-center gap-1.5 rounded-xl px-2 text-caption font-bold text-blue-600 transition-colors hover:bg-blue-50 focus-visible:outline-2 focus-visible:outline-blue-600 disabled:cursor-not-allowed disabled:opacity-40'
const SUMMARY_CARD = 'flex min-w-0 flex-col gap-4 rounded-[22px] border border-line bg-surface-muted/60 p-4 sm:p-5'
const VALUE = 'num break-words text-[clamp(23px,4vw,30px)] font-bold leading-tight tracking-tight text-ink'

export default function FinancePage() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  const [today, setToday] = useState(todayDateKey)
  useEffect(() => { const timer = setInterval(() => setToday(todayDateKey()), 30000); return () => clearInterval(timer) }, [])
  return <Screen title="금융" back={false} tab wide compact>
    <FinanceTabs />
    {memberId && storeId ? <FinanceContent key={`${memberId}:${epoch}:${storeId}:${today}`} today={today} /> : <div className="rounded-card bg-surface-muted p-5"><p>자금 화면을 볼 매장을 먼저 선택해 주세요.</p><Link to="/" className={FINANCE_ACTION}>홈에서 매장 선택</Link></div>}
  </Screen>
}

export function FinanceContent({ today }) {
  const [input, setInput] = useState(FUNDS_INPUT)
  const query = useFinanceFundsPlan(input, today)
  // 요약의 7·30일 선택과 별개로 달력은 오늘부터 30일 계획을 유지한다. 같은 조건은 Query 캐시를 공유한다.
  const calendarQuery = useFinanceFundsPlan({ ...input, days: 30 }, today)
  const data = query.isError ? null : query.data
  const calendarData = calendarQuery.isError ? null : calendarQuery.data
  const projection = data?.projection
  const available = projection?.status === 'AVAILABLE'
  const [guide, setGuide] = useState(null)
  const [expenseDate, setExpenseDate] = useState(null)
  const guideTrigger = useRef(null)
  const openGuide = (next) => { guideTrigger.current = document.activeElement; setExpenseDate(null); setGuide(next) }
  const openExpenses = (date) => { guideTrigger.current = document.activeElement; setExpenseDate(date); setGuide('guidance') }
  const closeGuide = () => { setGuide(null); requestAnimationFrame(() => { if (guideTrigger.current?.isConnected) guideTrigger.current.focus({ preventScroll: true }) }) }
  const apply = (next) => { setInput(next); closeGuide() }
  const receipt = (amount, count) => query.isPending ? '조회 중…' : !data ? '확인 불가' : count ? formatCashflowAmount(amount) : data.settlements.missingScheduleCount ? '입금일 확인 필요' : '예정 내역 없음'
  const periods = <div role="group" aria-label="부족 자금 확인 기간" className="inline-flex shrink-0 rounded-full bg-surface-muted p-0.5">{[7, 30].map((days) => <button key={days} type="button" aria-pressed={input.days === days} className={`min-h-9 cursor-pointer rounded-full px-3 text-[12px] font-bold transition-colors focus-visible:outline-2 focus-visible:outline-blue-600 ${input.days === days ? 'bg-white text-ink shadow-sm' : 'text-ink-sub hover:text-blue-600'}`} onClick={() => setInput((current) => ({ ...current, days }))}>{days}일</button>)}</div>

  return <div className="flex min-w-0 flex-col gap-5 sm:gap-6">
    <div className="flex flex-wrap items-baseline gap-x-3 gap-y-1"><h2 className="text-[26px] font-bold tracking-tight text-ink sm:text-[30px]">자금현황</h2><p className="text-caption text-ink-sub sm:text-label">정산 예정 및 자금 흐름 캘린더 기준</p></div>
    {query.isError && <div className="rounded-card bg-danger-bg p-4"><InlineError>{query.error.message}</InlineError><button type="button" className={FINANCE_ACTION} disabled={query.isFetching} onClick={() => query.refetch()}>자금 안내 다시 조회</button></div>}
    {query.isPending && <Spinner showLabel label="매장 자금 내역을 불러오고 있어요" />}
    <section aria-label="오늘 입금 안내" className="flex flex-wrap items-center justify-between gap-3 rounded-[22px] border border-blue-100 bg-blue-50/80 p-4 sm:px-5">
      <div className="flex min-w-0 flex-1 items-center gap-3"><span aria-hidden="true" className="grid size-10 shrink-0 place-items-center rounded-2xl bg-white text-blue-600"><TrendingUp size={23} /></span><p className="text-[15px] font-bold leading-relaxed text-ink sm:text-h2">{query.isPending ? '오늘 입금 예정 내역을 확인하고 있어요.' : !data ? '입금 예정 자료를 확인하지 못했어요.' : data.settlements.todayCount > 0 ? <>오늘 <span className="text-blue-600">{formatCashflowAmount(data.settlements.todayAmount)}</span>이 입금될 예정이에요.</> : data.settlements.missingScheduleCount > 0 ? '입금 예정일을 확인할 내역이 있어요.' : '오늘 확인된 입금 예정 내역이 없어요.'}</p></div>
      <button type="button" className={`${ACTION} shrink-0 rounded-full border border-blue-200 bg-white px-4`} onClick={() => openGuide('guidance')}><Plus size={18} aria-hidden="true" />잔액·결제일 입력</button>
    </section>

    <div className="grid items-stretch gap-3 sm:gap-4 lg:grid-cols-3">
      <section aria-labelledby="funds-today-title" className={SUMMARY_CARD}>
        <div className="flex items-center justify-between gap-2"><h3 id="funds-today-title" className="text-label font-semibold text-ink-sub">오늘 입금 예정</h3><button type="button" aria-label="입금 예정 새로고침" disabled={query.isFetching} onClick={() => query.refetch()} className={ACTION}><RefreshCw size={17} aria-hidden="true" className={query.isFetching ? 'animate-spin' : undefined} /></button></div>
        <div className="flex-1"><p className={VALUE}>{receipt(data?.settlements.todayAmount, data?.settlements.todayCount)}</p><p className="mt-2 text-caption leading-relaxed text-ink-sub">입금일과 금액이 등록된 정산 내역 기준</p></div>
        <button type="button" className={`${ACTION} self-start border-t border-line pt-2`} onClick={() => openGuide('settlements')}>입금 예정 상세<ChevronRight size={15} aria-hidden="true" /></button>
      </section>
      <section aria-labelledby="funds-week-title" className={SUMMARY_CARD}>
        <div className="flex min-h-11 flex-wrap items-center justify-between gap-1"><h3 id="funds-week-title" className="text-label font-semibold text-ink-sub">이번 주 남은 입금</h3>{data && <span className="rounded-full bg-blue-50 px-2 py-1 text-[11px] font-bold text-blue-600">정산 계좌 {data.includedAccounts}곳 집계 중</span>}</div>
        <div className="flex-1"><p className={VALUE}>{receipt(data?.settlements.weekAmount, data?.settlements.weekCount)}</p><p className="mt-2 text-caption leading-relaxed text-ink-sub">오늘부터 이번 주 일요일까지 정산 예정 · 오늘 포함</p></div>
        {data?.includedAccounts !== 0 && <button type="button" className={`${ACTION} self-start border-t border-line pt-2`} onClick={() => openGuide('account')}>정산 계좌 관리<ChevronRight size={15} aria-hidden="true" /></button>}
      </section>
      <section aria-labelledby="funds-shortfall-title" className={SUMMARY_CARD}>
        <div className="flex min-h-11 flex-wrap items-center justify-between gap-2"><h3 id="funds-shortfall-title" className="text-label font-semibold text-ink-sub">부족 자금 확인</h3>{periods}</div>
        <div className="flex-1">{available ? <><p className={VALUE}>{projection.shortfall > 0 ? `${formatCashflowAmount(projection.shortfall)} 부족 예상` : '예정 지출을 감당해요'}</p><p className="mt-2 text-caption leading-relaxed text-ink-sub">{projection.shortfall > 0 ? `${formatCalendarDate(projection.firstShortfallDate)}부터 운영 기준보다 부족할 수 있어요.` : `등록한 예정 내역 기준으로 앞으로 ${input.days}일 자금을 유지해요.`}</p><p className="mt-2 text-caption text-ink-sub">최저 잔액 {formatCashflowAmount(projection.minimumBalance)} · {formatCalendarDate(projection.minimumDate)}</p></> : <><p className="text-[22px] font-bold leading-snug text-ink">{projection?.status === 'FORECAST_INCOMPLETE' ? '매출 예측 확인 필요' : '잔액·결제일 입력 필요'}</p><p className="mt-2 text-caption leading-relaxed text-ink-sub">{projection?.status === 'FORECAST_INCOMPLETE' ? '매출 예측이 빠진 날이 있어 예상 잔액을 확인할 수 없어요.' : `향후 ${input.days}일 정산·지출과 비교하려면 현재 잔액을 입력해 주세요.`}</p></>}</div>
        <button type="button" className={`${ACTION} self-start border-t border-line pt-2`} onClick={() => openGuide('guidance')}>{input.openingBalance == null ? '잔액·결제일 입력' : '입력 내용 수정'}<ChevronRight size={15} aria-hidden="true" /></button>
        {input.openingBalance != null && data?.undatedExpenses > 0 && <p role="status" className="text-caption text-warning">결제일이 없는 비용 {data.undatedExpenses}건은 아직 반영되지 않았어요.</p>}
        {projection?.status === 'FORECAST_INCOMPLETE' && <button type="button" className={`${ACTION} self-start`} onClick={() => setInput((current) => ({ ...current, depositDelayDays: null, receiptPercentage: null }))}>등록된 정산·지출만으로 계산하기</button>}
        {available && projection.shortfall > 0 && <button type="button" className={`${ACTION} self-start`} onClick={() => openGuide('support')}>정책자금·대출 안내<ChevronRight size={15} aria-hidden="true" /></button>}
        {data && input.openingBalance != null && <FundsPlanDetails data={data} />}
      </section>
    </div>
    {data?.settlements.overdueCount > 0 && <p role="status" className="rounded-xl bg-warning-bg px-4 py-3 text-caption text-warning">입금 예정일이 지난 정산 {data.settlements.overdueCount}건 · {formatCashflowAmount(data.settlements.overdueAmount)}이 있어요. 입금일을 확인해 주세요.</p>}
    {data?.includedAccounts === 0 && <div role="status" className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-warning/20 bg-warning-bg px-4 py-3"><p className="flex min-w-0 flex-1 items-start gap-2 text-caption text-ink"><Info size={17} aria-hidden="true" className="mt-0.5 shrink-0 text-warning" /><span>자금 흐름 캘린더를 확인하려면 계좌를 선택해 주세요.</span></p><button type="button" className={`${ACTION} shrink-0 bg-white`} onClick={() => openGuide('account')}>계좌 선택<ChevronRight size={15} aria-hidden="true" /></button></div>}

    <FinanceCashflowCalendar today={today} plannedDays={calendarData?.calendar ?? []} planThrough={calendarData?.through} planPending={calendarQuery.isPending} planError={calendarQuery.error} onRetryPlan={() => calendarQuery.refetch()} onEditExpenses={openExpenses} />
    <details className="group rounded-[22px] border border-line bg-white px-4 text-caption text-ink-sub sm:px-5">
      <summary className="flex min-h-16 cursor-pointer list-none flex-wrap items-center gap-x-3 gap-y-1 py-3 marker:hidden focus-visible:outline-2 focus-visible:outline-blue-600"><span className="flex items-center gap-2 text-label font-bold text-ink"><ChevronRight size={18} aria-hidden="true" className="transition-transform group-open:rotate-90" />필요할 때 보는 금융 안내</span><span className="text-[12px]">세금 적립·정책자금·사업자 카드 혜택</span><span className="ml-auto font-bold text-blue-600"><span className="group-open:hidden">펼쳐보기</span><span className="hidden group-open:inline">접기</span></span></summary>
      <div className="mb-3 flex flex-col divide-y divide-line">{[{ key: 'support', label: '정책자금·대출 안내' }, { key: 'reserve', label: '세금 예비 자금·파킹통장' }, { key: 'card', label: '사업자 카드 혜택' }].map((item) => <button key={item.key} type="button" className={`${ACTION} justify-between text-left`} onClick={() => openGuide(item.key)}>{item.label}<ChevronRight size={15} aria-hidden="true" /></button>)}</div>
    </details>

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
