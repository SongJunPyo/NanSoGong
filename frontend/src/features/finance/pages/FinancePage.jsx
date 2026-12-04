import { useEffect, useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { ChevronRight, Info, Landmark, RefreshCw, Wallet } from 'lucide-react'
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
import { FINANCE_ACTION, FINANCE_PRIMARY, FUNDS_INPUT } from '../fundsPlanModel'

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

function FinanceContent({ today }) {
  const [input, setInput] = useState(FUNDS_INPUT)
  const query = useFinanceFundsPlan(input, today)
  const data = query.isError ? null : query.data
  const projection = data?.projection
  const available = projection?.status === 'AVAILABLE'
  const [guide, setGuide] = useState(null)
  const guideTrigger = useRef(null)
  const openGuide = (next) => { guideTrigger.current = document.activeElement; setGuide(next) }
  const closeGuide = () => { setGuide(null); requestAnimationFrame(() => { if (guideTrigger.current?.isConnected) guideTrigger.current.focus({ preventScroll: true }) }) }
  const apply = (next) => { setInput(next); closeGuide() }
  const receipt = (amount, count) => query.isPending ? '조회 중…' : !data ? '다시 조회해 주세요' : count ? formatCashflowAmount(amount) : data.settlements.missingScheduleCount ? '입금일 확인 필요' : '예정 내역 없음'
  const periods = <div role="group" aria-label="부족 자금 확인 기간" className="flex shrink-0 rounded-xl bg-surface-muted p-1">{[7, 30].map((days) => <button key={days} type="button" aria-pressed={input.days === days} className={`${FINANCE_ACTION} ${input.days === days ? 'bg-white shadow-sm' : ''}`} onClick={() => setInput((current) => ({ ...current, days }))}>{days}일</button>)}</div>
  return <div className="flex min-w-0 flex-col gap-5 sm:gap-6">
    {query.isError && <div className="rounded-card bg-danger-bg p-4"><InlineError>{query.error.message}</InlineError><button type="button" className={FINANCE_ACTION} disabled={query.isFetching} onClick={() => query.refetch()}>자금 안내 다시 조회</button></div>}
    {query.isPending && <Spinner showLabel label="매장 자금 내역을 불러오고 있어요" />}
    <FinanceSection compact icon={<Landmark size={20} />} title="입금 예정" action={<button type="button" aria-label="입금 예정 새로고침" disabled={query.isFetching} onClick={() => query.refetch()} className={FINANCE_ACTION}><RefreshCw size={17} className={query.isFetching ? 'animate-spin' : undefined} /></button>}>
      <div className="grid gap-3 lg:grid-cols-[minmax(0,1fr)_auto] lg:items-center lg:gap-6">
        <div className="grid min-w-0 grid-cols-2 gap-3 lg:max-w-xl"><Summary label="오늘" value={receipt(data?.settlements.todayAmount, data?.settlements.todayCount)} /><Summary label="이번 주 남은 금액" value={receipt(data?.settlements.weekAmount, data?.settlements.weekCount)} /></div>
        <div className="flex flex-wrap justify-between gap-2 lg:justify-end"><button type="button" className={FINANCE_ACTION} onClick={() => openGuide('settlements')}>입금 예정 상세<ChevronRight size={15} /></button>{data?.includedAccounts !== 0 && <button type="button" className={FINANCE_ACTION} onClick={() => openGuide('account')}>정산 계좌 관리<ChevronRight size={15} /></button>}</div>
      </div>
      {data?.settlements.overdueCount > 0 && <p role="status" className="text-caption text-warning">입금 예정일이 지난 정산 {data.settlements.overdueCount}건 · {formatCashflowAmount(data.settlements.overdueAmount)}이 있어요. 입금일을 확인해 주세요.</p>}
    </FinanceSection>
    {data?.includedAccounts === 0 && <div role="status" className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-warning/20 bg-warning-bg px-4 py-3 shadow-sm">
      <p className="flex min-w-0 flex-1 items-start gap-2 text-caption text-ink"><Info size={17} aria-hidden="true" className="mt-0.5 shrink-0 text-warning" /><span>자금 흐름 캘린더를 확인하려면 계좌를 선택해 주세요.</span></p>
      <button type="button" className={`${FINANCE_ACTION} shrink-0 bg-white`} onClick={() => openGuide('account')}>계좌 선택<ChevronRight size={15} /></button>
    </div>}
    <FinanceCashflowCalendar plannedDays={data?.calendar ?? []} />
    <FinanceSection icon={<Wallet size={20} />} title="부족 자금 확인" action={periods}>
      {available ? <>
        <p className="text-label font-bold text-ink">{projection.shortfall > 0 ? `${formatCalendarDate(projection.firstShortfallDate)}부터 운영자금이 부족할 수 있어요.` : `앞으로 ${input.days}일, 등록한 예정 내역 기준으로 운영자금을 유지해요.`}</p>
        <div className="grid grid-cols-2 gap-3"><Summary label="운영 기준 대비 최대 부족액" value={formatCashflowAmount(projection.shortfall)} /><Summary label="가장 낮아지는 잔액" value={formatCashflowAmount(projection.minimumBalance)} /></div>
        <p className="text-caption text-ink-sub">{formatCalendarDate(projection.minimumDate)} 기준 · 입력 잔액 {formatCashflowAmount(projection.openingBalance)}</p>
      </> : <p className="text-caption text-ink-sub">{projection?.status === 'FORECAST_INCOMPLETE' ? '매출 예측이 빠진 날이 있어 예상 잔액을 확인할 수 없어요.' : '현재 잔액과 결제일을 입력하면 부족한 날짜와 금액을 확인할 수 있어요.'}</p>}
      {input.openingBalance != null && data?.undatedExpenses > 0 && <p role="status" className="text-caption text-warning">결제일이 없는 비용 {data.undatedExpenses}건은 아직 반영되지 않았어요.</p>}
      <button type="button" onClick={() => openGuide('guidance')} className={FINANCE_PRIMARY}>{input.openingBalance == null ? '잔액·결제일 입력' : '입력 내용 수정'}<ChevronRight size={16} /></button>
      {projection?.status === 'FORECAST_INCOMPLETE' && <button type="button" className={`${FINANCE_ACTION} self-start`} onClick={() => setInput((current) => ({ ...current, depositDelayDays: null, receiptPercentage: null }))}>등록된 정산·지출만으로 계산하기</button>}
      {available && projection.shortfall > 0 && <button type="button" className={`${FINANCE_ACTION} self-start`} onClick={() => openGuide('support')}>정책자금·대출 안내<ChevronRight size={15} /></button>}
      {data && input.openingBalance != null && <FundsPlanDetails data={data} />}
    </FinanceSection>
    <details className="rounded-card border border-line px-4 text-caption text-ink-sub">
      <summary className="min-h-11 cursor-pointer content-center font-bold text-ink">필요할 때 보는 금융 안내</summary>
      <div className="mb-3 flex flex-col divide-y divide-line">{[{ key: 'support', label: '정책자금·대출 안내' }, { key: 'reserve', label: '세금 예비 자금·파킹통장' }, { key: 'card', label: '사업자 카드 혜택' }].map((item) => <button key={item.key} type="button" className={`${FINANCE_ACTION} justify-between text-left`} onClick={() => openGuide(item.key)}>{item.label}<ChevronRight size={15} /></button>)}</div>
    </details>
    <FinanceGuideSheet guide={guide} onClose={closeGuide} />
    <FinanceAccountsSheet open={guide === 'account'} onClose={closeGuide} />
    <FinanceGuidanceSheet open={guide === 'guidance'} onClose={closeGuide} data={data} input={input} onApply={apply} />
    <FinanceReserveSheet open={guide === 'reserve'} onClose={closeGuide} data={data} input={input} onApply={apply} />
    <Sheet open={guide === 'support'} onOpenChange={(open) => { if (!open) closeGuide() }} title="정책자금·대출 안내" description="필요한 자금의 용도에 맞는 공식 안내를 확인해요."><FinanceFundingLinks /></Sheet>
    <Sheet open={guide === 'settlements'} onOpenChange={(open) => { if (!open) closeGuide() }} title="입금 예정 내역" description="입금일과 예정액이 등록된 미입금 정산이에요.">
      <div className="flex flex-col gap-3 pb-5">{data?.settlements.entries.length ? data.settlements.entries.map((row) => <div key={`${row.date}:${row.channel}`} className="flex flex-wrap items-center justify-between gap-2 rounded-card bg-surface-muted p-4"><div><p className="text-caption text-ink-sub">{formatCalendarDate(row.date)} · {row.count}건{row.date < data.asOfDate ? ' · 입금일 확인 필요' : ''}</p><p className="mt-1 text-label font-bold text-ink">{row.channel}</p></div><p className="num text-label font-bold text-woori-deep">{formatCashflowAmount(row.amount)}</p></div>) : <p className="text-label text-ink-sub">아직 확인된 입금 예정 내역이 없어요.</p>}{data?.settlements.missingScheduleCount > 0 && <p className="text-caption text-ink-sub">입금일·금액이 정해지지 않은 결제 {data.settlements.missingScheduleCount}건은 포함되지 않았어요.</p>}</div>
    </Sheet>
  </div>
}

function FinanceSection({ icon, title, action, children, compact = false }) {
  return <section className={`flex min-w-0 flex-col gap-4 rounded-card bg-surface-muted p-4 sm:p-5 ${compact ? 'lg:gap-2 lg:py-3' : ''}`}><div className="flex flex-wrap items-center justify-between gap-2"><h2 className="flex items-center gap-2 text-h2 font-bold text-ink"><span className="shrink-0 text-woori-deep" aria-hidden="true">{icon}</span>{title}</h2>{action}</div>{children}</section>
}

function Summary({ label, value }) {
  return <div className="min-w-0"><p className="text-caption text-ink-sub">{label}</p><p className="num mt-2 break-words text-[clamp(16px,4vw,24px)] font-bold leading-tight text-ink">{value}</p></div>
}
