import { useEffect, useState } from 'react'
import { Link, useLocation, useNavigate } from 'react-router-dom'
import { ChevronLeft, ChevronRight } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Card, P } from '@/components/common/ui'
import { InlineError } from '@/components/ui/inline-error'
import { useSalesPeriod } from '../queries'
import { OVERVIEW_PERIODS, overviewAnalysisPeriod, overviewChangeText, overviewChartOptions, overviewComparison, overviewComparisonCaption, overviewComparisonLabel, overviewRange, overviewShift, overviewTrendParams } from '../overviewModel'
import { sheetRequestPage } from '../salesAnalysisModel'
import SalesTabs from '../components/SalesTabs'
import WeeklySalesAnalysisCard from '../components/WeeklySalesAnalysisCard'
import SalesOverviewChart from '../components/SalesOverviewChart'
import SalesOverviewDateRange from '../components/SalesOverviewDateRange'
import SalesOverviewSummary from '../components/SalesOverviewSummary'
import SalesAiSummaryCard from '../components/SalesAiSummaryCard'
import { useStoreScope } from '@/hooks/useStoreScope'
import { useStoreDetails } from '@/hooks/useStoreSettings'
import { todayDateKey } from '@/utils/format'

export default function SalesPage() {
  const { memberId, epoch, storeId } = useStoreScope()
  return <Screen title="금융" back={false} tab wide compact>
    <SalesTabs />
    {!memberId ? <Card><P>로그인 후 매출을 조회할 수 있어요.</P><Link to="/login" className="font-bold text-woori-deep">로그인하기</Link></Card>
      : !storeId ? <Card><P>매출을 조회할 매장을 먼저 선택해 주세요.</P><Link to="/" className="font-bold text-woori-deep">홈에서 매장 선택</Link></Card>
        : <SalesContent key={`${memberId}:${epoch}:${storeId}`} storeId={storeId} />}
  </Screen>
}

function SalesContent({ storeId }) {
  const store = useStoreDetails(storeId)
  const [today] = useState(todayDateKey)
  const [mode, setMode] = useState('DAY')
  const [range, setRange] = useState(() => overviewRange('DAY', today, today))
  const [view, setView] = useState('HOUR_AVERAGE')
  const compare = overviewComparison(range, mode)
  const groupBy = view === 'HOUR' ? 'HOUR' : 'DAY'
  const query = useSalesPeriod({ ...range, groupBy, compareFrom: compare.from, compareTo: compare.to })
  const trendParams = overviewTrendParams(range, mode, view, today)
  const extraTrend = ['WEEK', 'MONTH', 'DAY'].includes(view) && (trendParams.from !== range.from || trendParams.to !== range.to || trendParams.groupBy !== groupBy)
  const trendQuery = useSalesPeriod(trendParams, extraTrend)
  const data = query.data
  const next = overviewShift(range, mode, 1, today)
  const comparisonLabel = overviewComparisonLabel(range, mode, today)
  const analysisPeriod = overviewAnalysisPeriod(range, mode, today)
  // AI 도우미 알림의 '결과 보러 가기' (?aiSheet=diagnosis|actions&from=…): 진단한 기간으로 맞추고 팝업을 연다.
  // 지금 보는 기간의 진단 기간과 같으면 기간은 그대로 둔다. 읽은 뒤 주소에서 지워 새로 고침해도 다시 열지 않는다
  const location = useLocation()
  const navigate = useNavigate()
  const [sheetRequest, setSheetRequest] = useState(null)
  const [readSheetKey, setReadSheetKey] = useState(null)
  const sheetParams = new URLSearchParams(location.search)
  const sheet = sheetParams.get('aiSheet')
  if (sheet && readSheetKey !== location.key) {
    setReadSheetKey(location.key)
    const from = sheetParams.get('from')
    const to = sheetParams.get('to')
    if (from && to && to < today && (from !== analysisPeriod.from || to !== analysisPeriod.to || sheetParams.get('compareFrom') !== analysisPeriod.compareFrom)) {
      const nextMode = from === to ? 'DAY' : 'CUSTOM'
      setMode(nextMode)
      setRange({ from, to })
      setView(overviewChartOptions(nextMode)[0].value)
    }
    setSheetRequest({ id: location.key, page: sheetRequestPage(sheet) })
  }
  useEffect(() => {
    if (sheet) navigate({ pathname: location.pathname, hash: location.hash }, { replace: true, state: location.state })
  }, [sheet, navigate, location.pathname, location.hash, location.state])
  const chooseMode = (value) => { setMode(value); setRange(overviewRange(value, range.to, today)); setView(overviewChartOptions(value)[0].value) }
  const move = (step) => { const nextRange = overviewShift(range, mode, step, today); if (nextRange) setRange(nextRange) }
  return <section className="flex min-w-0 flex-col gap-5 sm:gap-6" aria-labelledby="sales-overview-title">
    <h2 id="sales-overview-title" className="text-h1 font-bold text-ink">매출현황</h2>
    <WeeklySalesAnalysisCard />
    <div className="flex min-w-0 items-center justify-between gap-1 sm:flex-wrap sm:gap-3">
      <div role="group" aria-label="매출 조회 기간" className="flex shrink-0 gap-0 sm:gap-3">{OVERVIEW_PERIODS.map((item) => <button key={item.value} type="button" aria-pressed={mode === item.value} onClick={() => chooseMode(item.value)} className={`cursor-pointer transition-colors duration-150 hover:bg-woori-tint hover:text-woori-deep active:bg-woori-tint/70 focus-visible:bg-woori-tint min-h-8 border-b-2 px-1 text-[12px] font-bold outline-offset-2 focus-visible:outline-2 focus-visible:outline-woori-blue sm:min-h-12 sm:px-3 sm:text-label ${mode === item.value ? 'border-ink text-ink' : 'border-transparent text-ink-sub'}`}>{item.label}</button>)}{mode === 'CUSTOM' && <span className="sr-only content-center border-b-[3px] border-ink px-2 text-caption font-bold sm:not-sr-only">직접 지정</span>}</div>
      <div className="ml-auto flex min-w-0 max-w-full items-stretch"><SalesOverviewDateRange range={range} today={today} onChange={(value) => { setRange(value); setMode('CUSTOM'); setView('DAY') }} />
        <button type="button" aria-label="이전 기간" onClick={() => move(-1)} className="grid min-h-8 w-6 shrink-0 place-items-center transition-colors duration-150 enabled:cursor-pointer enabled:hover:bg-woori-tint enabled:hover:text-woori-deep enabled:active:bg-woori-tint/70 focus-visible:outline-2 focus-visible:outline-woori-blue disabled:cursor-not-allowed border-y border-r border-line bg-white text-ink-sub sm:w-11"><ChevronLeft size={18} /></button>
        <button type="button" aria-label="다음 기간" disabled={!next} onClick={() => move(1)} className="grid min-h-8 w-6 shrink-0 place-items-center transition-colors duration-150 enabled:cursor-pointer enabled:hover:bg-woori-tint enabled:hover:text-woori-deep enabled:active:bg-woori-tint/70 focus-visible:outline-2 focus-visible:outline-woori-blue disabled:cursor-not-allowed rounded-r-xl border-y border-r border-line bg-white text-ink-sub disabled:opacity-30 sm:w-11"><ChevronRight size={18} /></button>
      </div>
    </div>
    <div id="ai-sales-analysis" tabIndex={-1} className="scroll-mt-32 outline-none">
      <SalesAiSummaryCard key={`${analysisPeriod.from}:${analysisPeriod.to}:${analysisPeriod.compareFrom}:${analysisPeriod.compareTo}`} period={analysisPeriod} compact analysisMode={range.from === range.to ? range.to === today ? 'TODAY' : 'DAY' : 'PERIOD'} sheetRequest={sheetRequest} onSheetRequestHandled={() => setSheetRequest(null)} comparisonDirection={Math.sign(Number(data?.comparison?.salesAmount?.amount ?? 0))} comparisonText={query.isLoading ? '매출을 조회하고 있어요.' : overviewChangeText(data?.comparison?.salesAmount, comparisonLabel)} />
    </div>
    {query.isError ? <Card tone="warn"><InlineError>{query.error.message}</InlineError><button type="button" onClick={() => query.refetch()} className="min-h-11 self-start font-bold text-woori-deep">다시 조회</button></Card> : <>
      <SalesOverviewSummary data={data} loading={query.isLoading} comparisonCaption={overviewComparisonCaption(range, mode)} />
      <SalesOverviewChart key={`${range.from}:${range.to}:${view}`} controls={<div role="group" aria-label="매출 차트 유형" className="flex min-w-0 flex-1 gap-1 overflow-x-auto">{overviewChartOptions(mode).map((item) => <button key={item.value} type="button" aria-pressed={view === item.value} onClick={() => setView(item.value)} className={`cursor-pointer transition-colors duration-150 hover:bg-woori-tint hover:text-woori-deep active:bg-woori-tint/70 focus-visible:bg-woori-tint min-h-11 shrink-0 whitespace-nowrap rounded-full px-3 sm:px-4 text-caption font-bold outline-offset-2 focus-visible:outline-2 focus-visible:outline-woori-blue sm:text-label ${view === item.value ? 'bg-surface-muted text-ink' : 'text-ink-sub'}`}>{item.label}</button>)}</div>} data={data} trend={extraTrend ? trendQuery.data : data} store={store.isError ? null : store.data} range={range} view={view} loading={query.isLoading || (extraTrend && trendQuery.isLoading)} error={extraTrend ? trendQuery.error : null} onRetry={() => trendQuery.refetch()} />
    </>}
  </section>
}
