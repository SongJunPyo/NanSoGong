import { useRef, useState } from 'react'
import { ChevronRight, Sparkles } from 'lucide-react'
import { Card, Pill } from '@/components/common/ui'
import { Sheet } from '@/components/ui/sheet'
import { InlineError } from '@/components/ui/inline-error'
import { Spinner } from '@/components/ui/loading'
import { useSalesAnalysis } from '../queries'
import { salesDateRangeLabel } from '../analytics'
import { ANALYSIS_ACTION_CATEGORIES, analysisView, causeKind, endedPeriod, formatAnalysisAsOf, formatAnalysisFinishedAt, jobProgressLabel, missingLabels } from '../salesAnalysisModel'
import { SalesAnalysisActions, SalesAnalysisReport } from './SalesAnalysisDetails'
import { todayDateKey } from '@/utils/format'

const textButton = 'inline-flex min-h-11 items-center gap-1 rounded-lg px-1 text-caption font-bold text-woori-deep hover:underline focus-visible:outline-2 focus-visible:outline-woori-blue disabled:opacity-40'

/**
 * 총매출과 같은 기간·비교 기간의 저장된 AI 결과만 요약한다. 자동 생성하지 않는다.
 * AI 분석은 어제까지만 한다 (오늘은 매출이 아직 다 들어오지 않았다): 기간이 오늘에 걸치면 어제까지로 자른다.
 */
export default function SalesAiSummaryCard({ period }) {
  // 오늘 날짜는 카드를 열 때 한 번만 정한다 (자정을 넘겨도 쿼리 키가 렌더마다 바뀌지 않게)
  const [today] = useState(() => todayDateKey())
  const ended = endedPeriod(period, today)
  if (!ended) {
    return <Card tone="line" gap="gap-2" pad="p-4 sm:p-5" className="border-l-4 border-l-woori-blue">
      <h2 className="flex items-center gap-2 text-h2 font-bold text-ink"><Sparkles size={19} aria-hidden="true" className="text-woori-blue" />AI 매출 분석</h2>
      <p className="text-label text-ink-sub">오늘 매출은 아직 다 들어오지 않아 AI 분석은 어제까지의 기간으로 할 수 있어요.</p>
    </Card>
  }
  return <SummaryCard period={ended} clipped={ended !== period} />
}

function SummaryCard({ period, clipped }) {
  const { analysis, job, jobError, overdue, startError, starting, start, recheck } = useSalesAnalysis(period)
  const view = analysisView({ data: analysis.data, isLoading: analysis.isLoading, error: analysis.error, job, startError, jobError, overdue })
  const busy = starting || Boolean(view.running)
  const [panel, setPanel] = useState(null)
  const [category, setCategory] = useState('ALL')
  const trigger = useRef(null)
  const open = (next, event) => { trigger.current = event.currentTarget; setPanel(next) }
  const close = () => {
    setPanel(null)
    requestAnimationFrame(() => { if (trigger.current?.isConnected) trigger.current.focus({ preventScroll: true }) })
  }
  const result = view.kind === 'result' ? view.result : null
  const missing = result ? missingLabels(result.missing) : []
  return <>
    <Card tone="line" gap="gap-3" pad="p-4 sm:p-5" className="border-l-4 border-l-woori-blue">
      <div className="flex flex-wrap items-center justify-between gap-x-3 gap-y-1">
        <div><h2 className="flex items-center gap-2 text-h2 font-bold text-ink"><Sparkles size={19} aria-hidden="true" className="text-woori-blue" />AI 매출 분석</h2><p className="mt-1 text-caption text-ink-sub">{salesDateRangeLabel(period)} 기준{clipped && ' · 오늘은 집계 중이라 어제까지'}</p></div>
        {result && <button type="button" className={textButton} disabled={busy} onClick={start}>{busy ? '분석 중…' : '다시 분석하기'}</button>}
      </div>
      {view.kind === 'loading' && <Spinner showLabel label="AI 매출 분석을 불러오는 중이에요" />}
      {view.kind === 'error' && <div><InlineError>{view.message}</InlineError><button type="button" className={textButton} disabled={analysis.isFetching} onClick={() => analysis.refetch()}>분석 결과 다시 조회</button></div>}
      {view.kind === 'empty' && !busy && <p className="text-label text-ink-sub">선택한 기간의 저장된 AI 분석이 아직 없어요.</p>}
      {busy && <div role="status" className="flex items-center gap-2 text-caption text-ink-sub"><Spinner size={15} />{jobProgressLabel(view.running)}{result && ' · 이전 결과를 표시하고 있어요.'}</div>}
      {view.lost && !busy && <div><InlineError>{view.lost}</InlineError><button type="button" className={textButton} onClick={recheck}>진행 상태 다시 확인</button></div>}
      {view.failure && !busy && <InlineError>{view.failure}{result && ' · 이전 분석 결과를 표시하고 있어요.'}</InlineError>}
      {result && <>
        <ul className="flex flex-col gap-3">
          {result.causes.slice(0, 3).map((cause, index) => <li key={`${index}:${cause.kind}`}>
            <p className="line-clamp-2 text-label font-bold text-ink">{cause.observed}</p>
            <p className="mt-0.5 line-clamp-1 text-caption text-ink-sub">{cause.kind !== 'OBSERVED' && `${causeKind(cause.kind).label} · `}{cause.basis}</p>
          </li>)}
        </ul>
        {!result.causes.length && <p className="text-label text-ink-sub">설명할 만한 변화를 찾지 못했어요.</p>}
        {(view.stale || missing.length > 0) && <div className="flex flex-wrap gap-2">{view.stale && <Pill tone="amber">자료 변경 · 이전 분석</Pill>}{missing.length > 0 && <Pill tone="amber">부족한 자료 확인 필요</Pill>}</div>}
        <p className="text-caption text-ink-sub">{[view.finishedAt && formatAnalysisFinishedAt(view.finishedAt), formatAnalysisAsOf(result.dataAsOf)].filter(Boolean).join(' · ')}</p>
        <div className="flex flex-wrap items-center justify-between gap-x-3 border-t border-line pt-1">
          <button type="button" className={textButton} onClick={(event) => open('report', event)}>보고서 자세히 보기<ChevronRight size={14} aria-hidden="true" /></button>
          <button type="button" className={textButton} onClick={(event) => open('actions', event)}>매출분석에 따른 AI 운영제안 보러가기<ChevronRight size={14} aria-hidden="true" /></button>
        </div>
      </>}
      {!result && view.kind !== 'loading' && view.kind !== 'error' && <div><button type="button" className={textButton} disabled={busy} onClick={start}>{busy ? '분석 중…' : 'AI 매출 분석하기'}</button></div>}
    </Card>
    <Sheet open={Boolean(panel && result)} onOpenChange={(next) => { if (!next) close() }} title={panel === 'actions' ? '매출분석에 따른 AI 운영제안' : 'AI 매출 보고서'}
      description={`분석 ${salesDateRangeLabel(period)} · 비교 ${salesDateRangeLabel({ from: period.compareFrom, to: period.compareTo })}`}>
      {result && <div className="flex flex-col gap-4 pb-5">
        {panel === 'actions' ? <>
          <div role="group" aria-label="운영제안 분류" className="flex flex-wrap gap-2">
            {ANALYSIS_ACTION_CATEGORIES.map((item) => <button key={item.value} type="button" aria-pressed={category === item.value} onClick={() => setCategory(item.value)} className={`min-h-11 rounded-full border px-3 text-caption font-bold focus-visible:outline-2 focus-visible:outline-woori-blue ${category === item.value ? 'border-woori-deep bg-woori-deep text-white' : 'border-line bg-white text-ink-sub'}`}>{item.label}</button>)}
          </div>
          {view.stale && <p className="text-caption text-warning">분석한 뒤 자료가 바뀌었어요. 이전 결과의 제안이에요.</p>}
          {missing.length > 0 && <p className="text-caption text-ink-sub">분석에 부족한 자료가 있어요. 보고서에서 근거를 함께 확인해 주세요.</p>}
          <SalesAnalysisActions actions={result.actions} category={category} />
          <button type="button" className={`${textButton} self-start`} onClick={() => setPanel('report')}>분석 보고서 보기<ChevronRight size={14} aria-hidden="true" /></button>
        </> : <SalesAnalysisReport result={result} finishedAt={view.finishedAt} stale={view.stale} rerunning={busy} includeActions={false} />}
      </div>}
    </Sheet>
  </>
}
