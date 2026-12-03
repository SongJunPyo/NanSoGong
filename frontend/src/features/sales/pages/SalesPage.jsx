import { useState } from 'react'
import { Link } from 'react-router-dom'
import { ChevronLeft, ChevronRight } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Card, P } from '@/components/common/ui'
import { InlineError } from '@/components/ui/inline-error'
import { useSalesPeriod } from '../queries'
import { formatSalesChangeAmount, formatSalesCount, formatSalesWon, salesConnectionNotice } from '../salesModel'
import { OVERVIEW_PERIODS, overviewAnalysisPeriod, overviewChangeText, overviewChartOptions, overviewComparison, overviewComparisonLabel, overviewRange, overviewShift, overviewTrendParams } from '../overviewModel'
import SalesTabs from '../components/SalesTabs'
import SalesOverviewChart from '../components/SalesOverviewChart'
import SalesOverviewDateRange from '../components/SalesOverviewDateRange'
import SalesOrderTypes from '../components/SalesOrderTypes'
import SalesAiSummaryCard from '../components/SalesAiSummaryCard'
import SalesProfitSummary from '../components/SalesProfitSummary'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import { todayDateKey } from '@/utils/format'

export default function SalesPage() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  return <Screen title="금융" back={false} tab wide compact>
    <SalesTabs />
    {!memberId ? <Card><P>로그인 후 매출을 조회할 수 있어요.</P><Link to="/login" className="font-bold text-woori-deep">로그인하기</Link></Card>
      : !storeId ? <Card><P>매출을 조회할 매장을 먼저 선택해 주세요.</P><Link to="/" className="font-bold text-woori-deep">홈에서 매장 선택</Link></Card>
        : <SalesContent key={`${memberId}:${epoch}:${storeId}`} />}
  </Screen>
}

function SalesContent() {
  const [today] = useState(todayDateKey)
  const [mode, setMode] = useState('DAY')
  const [range, setRange] = useState(() => overviewRange('DAY', today, today))
  const [view, setView] = useState('HOUR')
  const compare = overviewComparison(range, mode)
  const groupBy = view === 'HOUR' ? 'HOUR' : 'DAY'
  const query = useSalesPeriod({ ...range, groupBy, compareFrom: compare.from, compareTo: compare.to })
  const trendParams = overviewTrendParams(range, mode, view)
  const extraTrend = ['WEEK', 'MONTH', 'DAY'].includes(view) && (trendParams.from !== range.from || trendParams.to !== range.to || trendParams.groupBy !== groupBy)
  const trendQuery = useSalesPeriod(trendParams, extraTrend)
  const data = query.data
  const next = overviewShift(range, mode, 1, today)
  const comparisonLabel = overviewComparisonLabel(range, mode, today)
  const analysisPeriod = overviewAnalysisPeriod(range, mode, today)
  const chooseMode = (value) => { setMode(value); setRange(overviewRange(value, range.to, today)); setView(overviewChartOptions(value)[0].value) }
  const move = (step) => { const nextRange = overviewShift(range, mode, step, today); if (nextRange) setRange(nextRange) }
  const notice = data && salesConnectionNotice(data.connections)
  return <section className="flex min-w-0 flex-col gap-5 sm:gap-6" aria-labelledby="sales-overview-title">
    <div className="flex flex-wrap items-center gap-x-4 gap-y-1"><h2 id="sales-overview-title" className="text-h1 font-bold text-ink">매출현황</h2><span className="text-caption text-ink-sub">00시~자정 기준{range.to === today && ' · 오늘은 집계 중'}</span></div>
    <div className="flex flex-wrap items-center justify-between gap-3">
      <div role="group" aria-label="매출 조회 기간" className="flex gap-1 sm:gap-3">{OVERVIEW_PERIODS.map((item) => <button key={item.value} type="button" aria-pressed={mode === item.value} onClick={() => chooseMode(item.value)} className={`min-h-12 border-b-[3px] px-3 text-label font-bold outline-offset-2 focus-visible:outline-2 focus-visible:outline-woori-blue ${mode === item.value ? 'border-ink text-ink' : 'border-transparent text-ink-sub'}`}>{item.label}</button>)}{mode === 'CUSTOM' && <span className="content-center border-b-[3px] border-ink px-2 text-caption font-bold">직접 지정</span>}</div>
      <div className="flex max-w-full items-stretch"><SalesOverviewDateRange range={range} today={today} onChange={(value) => { setRange(value); setMode('CUSTOM'); setView('DAY') }} />
        <button type="button" aria-label="이전 기간" onClick={() => move(-1)} className="grid min-h-11 w-11 shrink-0 place-items-center border-y border-r border-line bg-white text-ink-sub"><ChevronLeft size={18} /></button>
        <button type="button" aria-label="다음 기간" disabled={!next} onClick={() => move(1)} className="grid min-h-11 w-11 shrink-0 place-items-center rounded-r-xl border-y border-r border-line bg-white text-ink-sub disabled:opacity-30"><ChevronRight size={18} /></button>
      </div>
    </div>
    <div id="ai-sales-analysis" tabIndex={-1} className="scroll-mt-32 outline-none"><SalesAiSummaryCard key={`${analysisPeriod.from}:${analysisPeriod.to}:${analysisPeriod.compareFrom}:${analysisPeriod.compareTo}`} period={analysisPeriod} compact comparisonDirection={Math.sign(Number(data?.comparison?.salesAmount?.amount ?? 0))} comparisonText={query.isLoading ? '매출을 조회하고 있어요.' : overviewChangeText(data?.comparison?.salesAmount, comparisonLabel)} /></div>
    {query.isError ? <Card tone="warn"><InlineError>{query.error.message}</InlineError><button type="button" onClick={() => query.refetch()} className="min-h-11 self-start font-bold text-woori-deep">다시 조회</button></Card> : <>
      {notice && <div role="status" className="rounded-input bg-warning-bg px-4 py-3 text-caption text-ink-sub">{notice}<Link to="/settings/integrations" className="ml-2 font-bold text-woori-deep underline">연동 관리</Link></div>}
      <div className="grid gap-3 lg:grid-cols-[minmax(0,2fr)_minmax(270px,1fr)]">
        <section aria-label="매출 요약" aria-busy={query.isLoading} className="grid min-w-0 gap-5 rounded-card bg-surface-muted p-5 sm:grid-cols-2 sm:p-6">
          <div className="min-w-0"><h3 className="text-label text-ink-sub">실매출{mode !== 'DAY' && ` · ${Math.round((Date.parse(range.to) - Date.parse(range.from)) / 86400000) + 1}일`}</h3><p className="num mt-2 break-words text-[28px] font-bold leading-tight text-ink lg:text-[32px]">{query.isLoading ? '…' : formatSalesWon(data?.totals?.salesAmount)}</p><Change value={data?.comparison?.salesAmount} label={comparisonLabel} /><SalesProfitSummary range={range} sales={data} neutral /></div>
          <div className="min-w-0"><h3 className="text-label text-ink-sub">주문건 / 건당 평균가</h3><p className="num mt-2 break-words text-[23px] font-bold leading-tight text-ink lg:text-[28px]">{query.isLoading ? '…' : `${formatSalesCount(data?.totals?.orderCount)} / ${formatSalesWon(data?.totals?.averageOrderValue)}`}</p><p className="num mt-2 text-caption text-ink-sub">{formatSalesChangeAmount(data?.comparison?.orderCount, '건') || '—'} / {formatSalesChangeAmount(data?.comparison?.averageOrderValue) || '—'}</p></div>
        </section>
        <SalesOrderTypes data={data} loading={query.isLoading} />
      </div>
      <div>
        <div role="group" aria-label="매출 차트 유형" className="flex flex-wrap gap-1">{overviewChartOptions(mode).map((item) => <button key={item.value} type="button" aria-pressed={view === item.value} onClick={() => setView(item.value)} className={`min-h-11 rounded-full px-4 text-caption font-bold sm:text-label ${view === item.value ? 'bg-surface-muted text-ink' : 'text-ink-sub hover:bg-surface-muted'}`}>{item.label}</button>)}</div>
        <SalesOverviewChart key={`${range.from}:${range.to}:${view}`} data={data} trend={extraTrend ? trendQuery.data : data} view={view} loading={query.isLoading || (extraTrend && trendQuery.isLoading)} error={extraTrend ? trendQuery.error : null} onRetry={() => trendQuery.refetch()} />
      </div>
    </>}
  </section>
}

function Change({ value, label }) {
  const amount = value?.amount
  return <p className={`num mt-2 text-caption ${amount > 0 ? 'text-danger' : amount < 0 ? 'text-woori-blue' : 'text-ink-sub'}`}>{label} 대비 {formatSalesChangeAmount(value) || '—'}</p>
}
