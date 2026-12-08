import { useEffect, useRef, useState } from 'react'
import { ChevronLeft, ChevronRight, Sparkles, TrendingDown, TrendingUp } from 'lucide-react'
import { Card } from '@/components/common/ui'
import { InlineError } from '@/components/ui/inline-error'
import { Spinner } from '@/components/ui/loading'
import { useSalesAnalysis } from '../queries'
import { ANALYSIS_ACTION_CATEGORIES, analysisIntro, analysisView, endedPeriod, shouldStartActions } from '../salesAnalysisModel'
import { SalesAnalysisActions } from './SalesAnalysisDetails'
import SalesAnalysisProgress from './SalesAnalysisProgress'
import SalesDiagnosisResult from './SalesDiagnosisResult'
import SalesDiagnosisSheet from './SalesDiagnosisSheet'
import SalesViewControl from './SalesViewControl'
import { diagnosisDescription } from '../salesDiagnosisModel'
import { todayDateKey } from '@/utils/format'
import { useAiSheetOpen } from '@/store/useAiJobNoticeStore'

const ACTION_TYPES = ['PURCHASE', 'COUPON', 'MENU']
const ACTION_CATEGORIES = ANALYSIS_ACTION_CATEGORIES.filter((item) => item.value !== 'REVIEW')
const ACTION_BUTTON = 'inline-flex min-h-11 cursor-pointer items-center justify-center gap-2 rounded-xl bg-woori-deep px-4 text-caption font-bold text-white transition hover:bg-woori-blue focus-visible:outline-2 focus-visible:outline-woori-blue disabled:cursor-not-allowed disabled:opacity-40'
const TEXT_BUTTON = 'min-h-11 cursor-pointer rounded-lg px-2 text-caption font-bold text-woori-deep hover:bg-woori-tint disabled:opacity-40'

export default function SalesAiSummaryCard({ period, compact = false, comparisonText, comparisonDirection = 0, analysisMode = 'PERIOD', sheetRequest = null, onSheetRequestHandled }) {
  const [today] = useState(todayDateKey)
  const ended = endedPeriod(period, today)
  if (!ended) return <Card className="assistant-guidance-area"><p className="text-caption text-ink-sub">AI 매출 진단은 어제까지의 기간을 선택해 주세요.</p></Card>
  return <DiagnosisFlow key={`${ended.from}:${ended.to}:${ended.compareFrom}:${ended.compareTo}`} period={ended} compact={compact} comparisonText={comparisonText} comparisonDirection={comparisonDirection} analysisMode={analysisMode} sheetRequest={sheetRequest} onSheetRequestHandled={onSheetRequestHandled} />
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

function DiagnosisFlow({ period, compact, comparisonText, comparisonDirection, analysisMode, sheetRequest, onSheetRequestHandled }) {
  const diagnosis = useSalesAnalysis({ ...period, stage: 'DIAGNOSIS' })
  const diagnosisView = viewOf(diagnosis)
  const diagnosisResult = diagnosisView.kind === 'result' ? diagnosisView.result : null
  const diagnosisId = diagnosis.analysis.data?.resultJobId ?? null
  const [open, setOpen] = useState(false)
  // 팝업이 열려 있으면 결과를 팝업이 보여 주므로 AI 도우미 알림을 띄우지 않는다
  useAiSheetOpen('SALES', open)
  const [page, setPage] = useState(0)
  const [category, setCategory] = useState('ALL')
  const [actionsFor, setActionsFor] = useState(null)
  const actionsCurrent = Boolean(diagnosisId && actionsFor === diagnosisId)
  const actionsEnabled = open && page === 1 && actionsCurrent
  const actions = useSalesAnalysis({ ...period, stage: 'ACTIONS', actionTypes: ACTION_TYPES, diagnosisJobId: actionsFor }, actionsEnabled)
  const actionsView = viewOf(actions)
  const actionsResult = actionsView.kind === 'result' ? actionsView.result : null
  const visibleActions = actionsResult?.actions.filter((action) => action.type !== 'REVIEW' && (category === 'ALL' || action.type === category)) ?? []
  const diagnosisBusy = running(diagnosis, diagnosisView)
  const actionsBusy = running(actions, actionsView)
  const trigger = useRef(null)
  const pageTitle = useRef(null)
  const requestedActions = useRef(new Set())
  const TrendIcon = comparisonDirection < 0 ? TrendingDown : TrendingUp
  const close = () => { setOpen(false); requestAnimationFrame(() => trigger.current?.focus({ preventScroll: true })) }
  const startDiagnosis = (event) => {
    trigger.current = event.currentTarget
    setPage(0)
    setCategory('ALL')
    setOpen(true)
    if (diagnosisView.kind === 'empty' && !diagnosisBusy && !diagnosisView.lost && !awaiting(diagnosis, diagnosisView)) diagnosis.start()
  }
  const movePage = (next) => {
    if (next === page || next < 0 || next > 1) return
    if (next === 1) {
      if (!diagnosisResult || !diagnosisId) return
      if (actionsFor !== diagnosisId) setCategory('ALL')
      setActionsFor(diagnosisId)
    }
    setPage(next)
    requestAnimationFrame(() => pageTitle.current?.focus({ preventScroll: true }))
  }
  // AI 도우미 알림에서 왔다: 새 작업을 시작하지 않고 팝업만 연다. 운영 제안은 진단 결과를 읽은 뒤 둘째 장으로 넘긴다
  const [pendingSheet, setPendingSheet] = useState(false)
  const [seenRequest, setSeenRequest] = useState(null)
  if (sheetRequest && seenRequest !== sheetRequest.id) {
    setSeenRequest(sheetRequest.id)
    setPage(0)
    setCategory('ALL')
    setOpen(true)
    setPendingSheet(sheetRequest.page === 1)
  }
  // 다른 기간을 골라 이 카드가 다시 그려져도 다시 열지 않게 요청을 지운다
  useEffect(() => { if (sheetRequest) onSheetRequestHandled?.() }, [sheetRequest, onSheetRequestHandled])
  if (pendingSheet && open) {
    if (diagnosisResult && diagnosisId) {
      setPendingSheet(false)
      setActionsFor(diagnosisId)
      setPage(1)
    } else if (!diagnosis.analysis.isFetching) setPendingSheet(false)
  }
  useEffect(() => {
    if (!shouldStartActions({ open, page, current: actionsCurrent, view: actionsView, fetching: actions.analysis.isFetching, busy: actionsBusy, awaiting: awaiting(actions, actionsView), requested: requestedActions.current.has(actionsFor) })) return
    // 운영 제안 화면으로 넘긴 진단 버전만 한 번 요청한다. 단순 진입·조회 실패로 재생성하지 않는다.
    requestedActions.current.add(actionsFor)
    actions.start()
  }, [open, page, actionsCurrent, actionsFor, actions, actionsView, actionsBusy])
  const button = <button type="button" disabled={diagnosis.analysis.isLoading} onClick={startDiagnosis} className="ml-auto inline-flex min-h-8 shrink-0 cursor-pointer items-center gap-1 rounded-lg bg-white px-2 text-[11px] font-bold whitespace-nowrap text-woori-deep shadow-sm transition hover:bg-woori-deep hover:text-white focus-visible:outline-2 focus-visible:outline-woori-blue active:scale-[0.98] disabled:cursor-wait disabled:opacity-50 sm:px-2.5 sm:text-caption"><Sparkles size={13} aria-hidden="true" />AI 매출 진단</button>
  return <>
    {compact ? <div className="assistant-guidance-area flex items-center gap-2 rounded-card bg-woori-tint px-3 py-3 sm:gap-3 sm:px-5"><TrendIcon size={20} aria-hidden="true" className={`shrink-0 ${comparisonDirection > 0 ? 'text-danger' : comparisonDirection < 0 ? 'text-woori-blue' : 'text-ink-sub'}`} /><p className="flex min-h-[2lh] min-w-0 flex-1 items-center text-[13px] font-bold leading-relaxed text-ink sm:text-label">{comparisonText}</p>{button}</div> : <Card className="assistant-guidance-area"><h2 className="text-h2 font-bold text-ink">AI 매출 진단</h2>{button}</Card>}
    <SalesDiagnosisSheet open={open} onOpenChange={(next) => { if (!next) close() }} description={diagnosisResult ? diagnosisDescription(diagnosisResult, period) : analysisIntro(analysisMode)} contentKey={page} onSwipe={(direction) => movePage(page + direction)} navigation={(diagnosisResult || page === 1) && <nav aria-label="AI 매출 진단 결과 페이지" className="flex items-center justify-between gap-3 border-b border-line pb-2">
      {page === 0 ? <span aria-hidden="true" className="size-11 shrink-0" /> : <button type="button" aria-label="이전: 매출 변화 원인" onClick={() => movePage(0)} className="grid size-11 shrink-0 cursor-pointer place-items-center rounded-xl text-woori-blue hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-woori-blue"><ChevronLeft size={22} aria-hidden="true" /></button>}
      <p ref={pageTitle} tabIndex={-1} role="status" className="flex items-center gap-2 text-label font-bold text-ink outline-none">{page === 0 ? '매출 변화 원인' : '운영 제안'}<span className="text-caption font-medium text-ink-sub">{page + 1} / 2</span></p>
      {page === 1 ? <span aria-hidden="true" className="size-11 shrink-0" /> : <button type="button" aria-label="다음: 운영 제안" disabled={!diagnosisResult || !diagnosisId} onClick={() => movePage(1)} className="grid size-11 shrink-0 cursor-pointer place-items-center rounded-xl text-woori-blue hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-woori-blue disabled:cursor-default disabled:text-ink-mute/30 disabled:hover:bg-transparent"><ChevronRight size={22} aria-hidden="true" /></button>}
    </nav>}>
      <div className="flex flex-col gap-5 pb-5">
        {page === 0 ? <>
          <JobFeedback api={diagnosis} view={diagnosisView} task="DIAGNOSIS" />
          {diagnosisView.kind === 'empty' && !diagnosisBusy && !diagnosisView.lost && !awaiting(diagnosis, diagnosisView) && <button type="button" className={ACTION_BUTTON} onClick={diagnosis.start}>AI 원인 진단 시작</button>}
          {diagnosisResult && <SalesDiagnosisResult result={diagnosisResult} period={period} enabled={open} stale={diagnosisView.stale} />}
        </> : !actionsCurrent ? <div className="flex flex-col gap-3"><p role="status" className="text-caption text-ink-sub">진단 자료가 바뀌었어요. 원인을 다시 확인해 주세요.</p><button type="button" className={TEXT_BUTTON} onClick={() => movePage(0)}>원인 분석으로 돌아가기</button></div> : <section aria-label="AI 운영 제안" className="flex flex-col gap-3">
            <SalesViewControl label="운영 제안 카테고리" items={ACTION_CATEGORIES} value={category} onChange={setCategory} />
            <JobFeedback api={actions} view={actionsView} task="ACTIONS" />
            {actionsView.kind === 'empty' && actionsView.failure && !actionsBusy && !actionsView.lost && !awaiting(actions, actionsView) && <button type="button" className={ACTION_BUTTON} onClick={actions.start}>운영 제안 다시 시도</button>}
            {actionsResult && <>
              <SalesAnalysisActions actions={visibleActions} showDisclaimer={false} />
              {actionsView.stale && <p className="text-caption text-warning">제안 뒤 자료가 바뀌었어요. 저장된 운영 제안을 표시하고 있어요.</p>}
            </>}
          </section>}
      </div>
    </SalesDiagnosisSheet>
  </>
}
