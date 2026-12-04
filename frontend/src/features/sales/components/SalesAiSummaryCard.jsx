import { useRef, useState } from 'react'
import { Sparkles, TrendingDown, TrendingUp } from 'lucide-react'
import { Card } from '@/components/common/ui'
import { Sheet } from '@/components/ui/sheet'
import { InlineError } from '@/components/ui/inline-error'
import { Spinner } from '@/components/ui/loading'
import { useSalesAnalysis } from '../queries'
import { salesDateRangeLabel } from '../analytics'
import { analysisIntro, analysisView, endedPeriod, formatAnalysisAsOf, formatAnalysisFinishedAt, missingLabels } from '../salesAnalysisModel'
import { SalesAnalysisActions } from './SalesAnalysisDetails'
import SalesAnalysisProgress from './SalesAnalysisProgress'
import SalesAnalysisCauses from './SalesAnalysisCauses'
import { todayDateKey } from '@/utils/format'

const TOPICS = [{ value: 'PURCHASE', label: '발주' }, { value: 'COUPON', label: '프로모션' }, { value: 'MENU', label: '메뉴' }]
const ACTION_BUTTON = 'inline-flex min-h-11 cursor-pointer items-center justify-center gap-2 rounded-xl bg-woori-deep px-4 text-caption font-bold text-white transition hover:bg-woori-blue focus-visible:outline-2 focus-visible:outline-woori-blue disabled:cursor-not-allowed disabled:opacity-40'
const TEXT_BUTTON = 'min-h-11 cursor-pointer rounded-lg px-2 text-caption font-bold text-woori-deep hover:bg-woori-tint disabled:opacity-40'

export default function SalesAiSummaryCard({ period, compact = false, comparisonText, comparisonDirection = 0, analysisMode = 'PERIOD' }) {
  const [today] = useState(todayDateKey)
  const ended = endedPeriod(period, today)
  if (!ended) return <Card><p className="text-caption text-ink-sub">AI 매출 진단은 어제까지의 기간을 선택해 주세요.</p></Card>
  return <DiagnosisFlow key={`${ended.from}:${ended.to}:${ended.compareFrom}:${ended.compareTo}`} period={ended} compact={compact} comparisonText={comparisonText} comparisonDirection={comparisonDirection} analysisMode={analysisMode} />
}

const viewOf = (api) => analysisView({ data: api.analysis.data, isLoading: api.analysis.isLoading, error: api.analysis.error, job: api.job, startError: api.startError, jobError: api.jobError, overdue: api.overdue })
const running = (api, view) => api.starting || Boolean(view.running)
const awaiting = (api, view) => api.job?.status === 'SUCCEEDED' && view.kind !== 'result'

function JobFeedback({ api, view, task }) {
  const busy = running(api, view)
  return <>
    {(view.kind === 'loading' || awaiting(api, view) && api.analysis.isFetching) && !busy && !api.analysis.isError && <Spinner showLabel label="저장된 AI 결과를 불러오고 있어요" />}
    {awaiting(api, view) && !api.analysis.isFetching && !api.analysis.isError && !busy && <div><InlineError>완료된 AI 결과를 아직 확인할 수 없어요.</InlineError><button type="button" className={TEXT_BUTTON} onClick={() => api.analysis.refetch()}>결과 다시 조회</button></div>}
    {busy && <SalesAnalysisProgress key={`${task}:${api.job?.jobId ?? 'starting'}:${api.starting ? 'STARTING' : view.running?.status}`} task={task} status={api.starting ? 'STARTING' : view.running?.status} />}
    {view.kind === 'error' && <div><InlineError>{view.message}</InlineError><button type="button" className={TEXT_BUTTON} disabled={api.analysis.isFetching} onClick={() => api.analysis.refetch()}>결과 다시 조회</button></div>}
    {view.lost && !busy && <div><InlineError>{view.lost}</InlineError><button type="button" className={TEXT_BUTTON} onClick={api.recheck}>진행 상태 다시 확인</button></div>}
    {view.failure && !busy && <InlineError>{view.failure}</InlineError>}
  </>
}

function DiagnosisFlow({ period, compact, comparisonText, comparisonDirection, analysisMode }) {
  const diagnosis = useSalesAnalysis({ ...period, stage: 'DIAGNOSIS' })
  const diagnosisView = viewOf(diagnosis)
  const diagnosisResult = diagnosisView.kind === 'result' ? diagnosisView.result : null
  const diagnosisId = diagnosis.analysis.data?.resultJobId ?? null
  const [open, setOpen] = useState(false)
  const [topics, setTopics] = useState([])
  const [confirmed, setConfirmed] = useState(null)
  const [showActions, setShowActions] = useState(false)
  const currentConfirmation = confirmed?.diagnosisId === diagnosisId ? confirmed : null
  const actionTypes = currentConfirmation?.topics ?? []
  const actionsEnabled = Boolean(diagnosisResult && diagnosisId && actionTypes.length)
  const actions = useSalesAnalysis({ ...period, stage: 'ACTIONS', actionTypes, diagnosisJobId: diagnosisId }, actionsEnabled)
  const actionsView = viewOf(actions)
  const actionsResult = actionsView.kind === 'result' ? actionsView.result : null
  const diagnosisBusy = running(diagnosis, diagnosisView)
  const actionsBusy = running(actions, actionsView)
  const trigger = useRef(null)
  const TrendIcon = comparisonDirection < 0 ? TrendingDown : TrendingUp
  const close = () => { setOpen(false); requestAnimationFrame(() => trigger.current?.focus({ preventScroll: true })) }
  const startDiagnosis = (event) => {
    trigger.current = event.currentTarget
    setOpen(true)
    if (diagnosisView.kind === 'empty' && !diagnosisBusy && !diagnosisView.lost && !awaiting(diagnosis, diagnosisView)) diagnosis.start()
  }
  const chooseTopic = (value) => {
    if (actionsBusy) return
    setTopics((current) => value === 'ALL' ? current.length === TOPICS.length ? [] : TOPICS.map((topic) => topic.value) : current.includes(value) ? current.filter((item) => item !== value) : [...current, value])
    setConfirmed(null)
    setShowActions(false)
  }
  const startActions = () => {
    if (!currentConfirmation) return
    setShowActions(true)
    if (actionsView.kind === 'empty' && !actionsBusy && !actionsView.lost && !awaiting(actions, actionsView)) actions.start()
  }
  const button = <button type="button" disabled={diagnosis.analysis.isLoading} onClick={startDiagnosis} className="assistant-action ml-auto inline-flex min-h-8 shrink-0 cursor-pointer items-center gap-1 rounded-lg bg-white px-2 text-[11px] font-bold whitespace-nowrap text-woori-deep shadow-sm transition hover:bg-woori-deep hover:text-white focus-visible:outline-2 focus-visible:outline-woori-blue active:scale-[0.98] disabled:cursor-wait disabled:opacity-50 sm:px-2.5 sm:text-caption"><Sparkles size={13} aria-hidden="true" />AI 매출 진단</button>
  return <>
    {compact ? <div className="flex items-center gap-2 rounded-card bg-woori-tint px-3 py-3 sm:gap-3 sm:px-5"><TrendIcon size={20} aria-hidden="true" className={`shrink-0 ${comparisonDirection > 0 ? 'text-danger' : comparisonDirection < 0 ? 'text-woori-blue' : 'text-ink-sub'}`} /><p className="flex min-h-[2lh] min-w-0 flex-1 items-center text-[13px] font-bold leading-relaxed text-ink sm:text-label">{comparisonText}</p>{button}</div> : <Card><h2 className="text-h2 font-bold text-ink">AI 매출 진단</h2>{button}</Card>}
    <Sheet open={open} onOpenChange={(next) => { if (!next) close() }} title={<span className="flex items-center gap-2"><Sparkles size={19} aria-hidden="true" className="text-woori-blue" />AI 매출 진단</span>} description={diagnosisResult ? `${salesDateRangeLabel(diagnosisResult.period ?? period)} 기준` : analysisIntro(analysisMode)}>
      <div className="flex flex-col gap-5 pb-5">
        <JobFeedback api={diagnosis} view={diagnosisView} task="DIAGNOSIS" />
        {diagnosisView.kind === 'empty' && !diagnosisBusy && !diagnosisView.lost && !awaiting(diagnosis, diagnosisView) && <button type="button" className={ACTION_BUTTON} onClick={diagnosis.start}>AI 원인 진단 시작</button>}
        {diagnosisResult && <>
          <section aria-label="원인 분석" className="flex flex-col gap-3">
            <h3 className="text-label font-bold text-ink">원인 분석</h3>
            <SalesAnalysisCauses causes={diagnosisResult.causes} limit={3} />
            {diagnosisResult.missing?.length > 0 && <ul aria-label="분석 자료 확인 안내" className="list-disc pl-4 text-caption text-ink-sub">{missingLabels(diagnosisResult.missing).map((line) => <li key={line}>{line}</li>)}</ul>}
            {diagnosisView.stale && <p className="text-caption text-warning">진단 뒤 자료가 바뀌었어요. 저장된 진단을 표시하고 있어요.</p>}
          </section>
          <section aria-label="운영 제안 주제 선택" className="flex flex-col gap-3 border-t border-line pt-4">
            <h3 className="text-label font-bold text-ink">보고 싶은 제안 주제를 선택해 주세요.</h3>
            <div role="group" aria-label="보고 싶은 제안 주제" className="flex flex-wrap gap-2">{[{ value: 'ALL', label: '전체' }, ...TOPICS].map((topic) => {
              const selected = topic.value === 'ALL' ? topics.length === TOPICS.length : topics.includes(topic.value)
              return <button key={topic.value} type="button" aria-pressed={selected} disabled={actionsBusy} onClick={() => chooseTopic(topic.value)} className={`min-h-11 cursor-pointer rounded-full border px-4 text-caption font-bold transition-colors focus-visible:outline-2 focus-visible:outline-woori-blue disabled:cursor-not-allowed disabled:opacity-50 ${selected ? 'border-woori-deep bg-woori-deep text-white' : 'border-line bg-white text-ink-sub hover:bg-woori-tint hover:text-woori-deep'}`}>{topic.label}</button>
            })}</div>
            {!currentConfirmation && <button type="button" className={`${ACTION_BUTTON} self-end`} disabled={!topics.length} onClick={() => { setConfirmed({ diagnosisId, topics: [...topics].sort() }); setShowActions(false) }}>선택 확인</button>}
            {currentConfirmation && <button type="button" className={ACTION_BUTTON} disabled={actions.analysis.isLoading || actionsBusy} onClick={startActions}><Sparkles size={16} aria-hidden="true" />AI 운영 제안</button>}
          </section>
          {showActions && currentConfirmation && <section aria-label="AI 운영 제안" className="flex flex-col gap-3 border-t border-line pt-4">
            <h3 className="text-label font-bold text-ink">AI 운영 제안</h3>
            <JobFeedback api={actions} view={actionsView} task="ACTIONS" />
            {actionsResult && <>
              <SalesAnalysisActions actions={actionsResult.actions.filter((action) => action.type === 'REVIEW' || actionTypes.includes(action.type))} />
              {actionsView.stale && <p className="text-caption text-warning">제안 뒤 자료가 바뀌었어요. 저장된 운영 제안을 표시하고 있어요.</p>}
              {actionsResult.missing?.length > 0 && <ul className="list-disc pl-4 text-caption text-ink-sub">{missingLabels(actionsResult.missing).map((line) => <li key={line}>{line}</li>)}</ul>}
              <p className="text-[11px] text-ink-sub">{[actionsView.finishedAt && formatAnalysisFinishedAt(actionsView.finishedAt), formatAnalysisAsOf(actionsResult.dataAsOf)].filter(Boolean).join(' · ')}</p>
            </>}
          </section>}
        </>}
      </div>
    </Sheet>
  </>
}
