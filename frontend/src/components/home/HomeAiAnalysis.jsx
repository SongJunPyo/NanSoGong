import { Link } from 'react-router-dom'
import { ChevronRight, RefreshCw, Sparkles } from 'lucide-react'
import AiThinking from '@/components/common/AiThinking'
import { Skeleton } from '@/components/ui/loading'
import { homeTimestamp } from '@/features/home/homeModel'
import {
  CONFLICT_KIND_LABEL, HOME_PREVIEW_LIMIT, TASK_TYPE_LABEL, URGENCY_LABEL, analysisAnnouncement, canRequestAnalysis, homeAnalysisView, jobProgressLabel,
  labelOf, missingLabel, staleMessage, statusText, suggestionLink, topTasks,
} from '@/features/home/homeAnalysisModel'

export function HomeTaskRow({ task, compact = false }) {
  const to = suggestionLink(task.type, task.suggestionId) ?? (compact ? '/suggestions' : null)
  if (compact) return <Link to={to} title={task.title} className="flex min-h-12 min-w-0 items-center gap-2 rounded-input border border-line px-3 py-2 text-label hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-woori-blue">
    <span aria-hidden="true" className={`size-1.5 shrink-0 rounded-full ${task.urgency === 'URGENT' ? 'bg-danger' : 'bg-woori-blue'}`} />
    {task.urgency === 'URGENT' && <span className="sr-only">긴급: </span>}
    <span className="min-w-0 flex-1 truncate font-medium text-ink">{task.title}</span>
    <ChevronRight size={16} aria-hidden="true" className="shrink-0 text-woori-deep" />
  </Link>
  const status = statusText(task.suggestionStatus)
  const body = <>
    <span className="flex flex-wrap items-center gap-1.5">
      <span className={`rounded-md px-1.5 py-0.5 text-[11px] font-bold ${task.urgency === 'URGENT' ? 'bg-danger-bg text-danger' : 'bg-surface-muted text-ink-sub'}`}>{labelOf(URGENCY_LABEL, task.urgency)}</span>
      <span className="text-[11px] font-bold text-woori-deep">{labelOf(TASK_TYPE_LABEL, task.type)}</span>
      {status && <span className="text-[11px] text-ink-sub">· 제안 {status}</span>}
    </span>
    <span className="mt-1 block text-label font-bold text-ink">{task.title}</span>
    <span className="block text-caption text-ink-sub">{task.reason}</span>
  </>
  return to
    ? <Link to={to} className="flex min-h-14 items-center gap-2 rounded-input border border-line px-3 py-2 hover:bg-woori-tint"><span className="min-w-0 flex-1">{body}</span><ChevronRight size={16} aria-hidden="true" className="shrink-0 text-woori-deep" /></Link>
    : <div className="rounded-input border border-line px-3 py-2">{body}</div>
}

function ConflictRow({ conflict, types }) {
  const to = suggestionLink(types?.get(conflict.suggestionId), conflict.suggestionId)
  const related = conflict.relatedSuggestionId
  const body = <>
    <span className="text-[11px] font-bold text-warning">{labelOf(CONFLICT_KIND_LABEL, conflict.kind)}</span>
    <span className="mt-1 block text-label text-ink">{conflict.reason}</span>
    <span className="block text-caption text-ink-sub">
      제안 #{conflict.suggestionId}{statusText(conflict.suggestionStatus) && ` (${statusText(conflict.suggestionStatus)})`}
      {related && ` · 제안 #${related}${statusText(conflict.relatedSuggestionStatus) ? ` (${statusText(conflict.relatedSuggestionStatus)})` : ''}`}
    </span>
  </>
  return to
    ? <Link to={to} className="flex min-h-14 items-center gap-2 rounded-input border border-line px-3 py-2 hover:bg-woori-tint"><span className="min-w-0 flex-1">{body}</span><ChevronRight size={16} aria-hidden="true" className="shrink-0 text-woori-deep" /></Link>
    : <div className="rounded-input border border-line px-3 py-2">{body}</div>
}

/**
 * 홈 AI 운영 분석 (#368). 브리핑 aiAnalysis 의 결과 · 진행 중 · 실패 · 결과 없음 · 오래됨을 서버 값 그대로 보여 준다.
 * compact: 홈 카드 (요약 · 할 일 3개 · 충돌 수), 아니면 전체보기 (할 일 · 충돌 · 부족한 자료 전부).
 * 제안은 검토 화면으로 이동만 하고 발주 · 쿠폰을 실행하지 않는다.
 */
export default function HomeAiAnalysis({ analysis, compact = false, embedded = false, suggestionTypes }) {
  const view = homeAnalysisView(analysis)
  const busy = Boolean(view.busy)
  const result = view.result
  const tasks = compact ? topTasks(result, HOME_PREVIEW_LIMIT) : result?.tasks ?? []
  const conflicts = result?.conflicts ?? []
  const missing = result?.missing ?? []
  const stale = staleMessage(view)

  return <section aria-labelledby={embedded ? undefined : compact ? 'home-ai-title' : 'home-ai-full-title'} aria-label={embedded ? 'AI 운영 분석 결과' : undefined} aria-busy={busy} className={embedded ? 'flex min-w-0 flex-col gap-4' : 'flex min-w-0 flex-col gap-3 rounded-card border border-woori-blue/30 bg-woori-tint p-3 sm:p-4'}>
    {!embedded && <div className="flex flex-wrap items-center gap-2">
      <Sparkles size={16} aria-hidden="true" className="text-woori-deep" />
      <h3 id={compact ? 'home-ai-title' : 'home-ai-full-title'} className="text-[16px] font-bold text-woori-deep">AI 운영 분석</h3>
      {busy ? <span className="rounded-md bg-woori-tint px-2 py-0.5 text-[12px] font-bold text-woori-deep">분석 중</span>
        : stale ? <span className="rounded-md bg-warning-bg px-2 py-0.5 text-[12px] font-bold text-warning">오래된 분석</span>
          : view.kind === 'result' && <span className="rounded-md bg-woori-tint px-2 py-0.5 text-[12px] font-bold text-woori-deep">오늘 분석</span>}
    </div>}

    {view.kind === 'loading' && <div role="status" aria-label="AI 운영 분석을 불러오는 중이에요"><Skeleton className="h-16 w-full" /></div>}
    {view.kind === 'error' && <div role="alert" className="flex flex-wrap items-center gap-2 text-caption text-danger"><span>{view.message}</span>
      {view.retryable && <button type="button" onClick={analysis.retry} className="min-h-11 font-bold text-woori-deep">다시 불러오기</button>}</div>}
    {/* 화면 읽기 프로그램에 완료 · 결과 없음 · 실패를 짧게 알린다 (내용 전체는 다시 읽히지 않는다) */}
    <p aria-live="polite" className="sr-only">{analysisAnnouncement(view)}</p>

    {/* 분석을 요청했거나 진행 중이면 내용 자리를 AI 생각 중 그림으로 바꾼다 (메뉴 추천과 같은 그림). 끝나면 브리핑을 다시 읽어 결과 · 실패를 보여 준다 */}
    {busy && <div className="flex justify-center py-6"><AiThinking state="composing" showLabel label={view.running ? jobProgressLabel(view.running) : analysis.starting ? 'AI 분석을 요청하고 있어요…' : '분석 결과를 불러오고 있어요…'} className="text-center" /></div>}

    {!busy && <>
      {view.lost && <div role="status" className="flex flex-wrap items-center gap-2 text-caption text-ink-sub"><span>{view.lost}</span><button type="button" onClick={analysis.recheck} className="min-h-11 font-bold text-woori-deep">다시 확인</button></div>}
      {view.failure && <p role="alert" className="rounded-input bg-danger-bg p-3 text-caption text-danger">{view.failure}{result && ' 이전 분석 결과를 함께 보여 드려요.'}</p>}
      {stale && <p role="status" className="rounded-input bg-warning-bg p-3 text-caption text-warning">{stale}</p>}

      {view.kind === 'empty' && !view.running && !view.failure && <p className="text-caption text-ink-sub">아직 오늘의 AI 운영 분석 결과가 없어요.</p>}

      {result && <>
        <ul aria-label="AI 요약" className="flex list-disc flex-col gap-1 pl-5 text-label text-ink">
          {result.summary.map((line, index) => <li key={index}>{line}</li>)}
        </ul>
        {tasks.length > 0 && <div className="flex flex-col gap-2">
          <h4 className="text-caption font-bold text-ink-sub">처리할 일 {result.tasks.length}건</h4>
          <ul aria-label="처리할 일" className="flex flex-col gap-2">{tasks.map((task, index) => <li key={index}><HomeTaskRow task={task} /></li>)}</ul>
        </div>}
        {compact ? conflicts.length > 0 && <p className="text-caption font-bold text-warning">제안 충돌 {conflicts.length}건 · 전체 보기에서 확인해 주세요.</p>
          : conflicts.length > 0 && <div className="flex flex-col gap-2">
            <h4 className="text-caption font-bold text-ink-sub">제안 충돌 {conflicts.length}건</h4>
            <p className="text-caption text-ink-sub">충돌 표시는 참고용이에요. 승인을 막지 않으니 각 제안 화면에서 확인해 주세요.</p>
            <ul aria-label="제안 충돌" className="flex flex-col gap-2">{conflicts.map((conflict, index) => <li key={index}><ConflictRow conflict={conflict} types={suggestionTypes} /></li>)}</ul>
          </div>}
        {!compact && missing.length > 0 && <div className="flex flex-col gap-1">
          <h4 className="text-caption font-bold text-ink-sub">부족한 자료</h4>
          <ul aria-label="부족한 자료" className="flex list-disc flex-col gap-0.5 pl-5 text-caption text-ink-sub">{missing.map((code) => <li key={code}>{missingLabel(code)}</li>)}</ul>
        </div>}
        {compact && missing.length > 0 && <p className="text-caption text-ink-sub">부족한 자료 {missing.length}개 · 일부 자료 없이 분석했어요.</p>}
        <p className="text-[11px] text-ink-sub">분석에 쓴 자료 · {homeTimestamp(result.dataAsOf)}{!compact && view.finishedAt && ` · 분석 완료 ${homeTimestamp(view.finishedAt).replace(/ 기준$/, '')}`} · AI 분석은 참고용이에요.</p>
      </>}

    </>}

    <div className="flex flex-wrap items-center justify-between gap-2">
      {!busy && canRequestAnalysis(view) && <button type="button" onClick={() => analysis.request(view.refresh)}
        className="inline-flex min-h-11 items-center gap-1.5 rounded-input border border-woori-deep px-3 text-caption font-bold text-woori-deep">
        <RefreshCw size={14} aria-hidden="true" />{view.kind === 'result' ? '다시 분석' : '분석 시작'}
      </button>}
      {compact && <Link to="/suggestions" className="ml-auto inline-flex min-h-11 items-center text-caption font-bold text-woori-deep">AI 운영 제안 전체 보기 <ChevronRight size={16} aria-hidden="true" /></Link>}
    </div>
  </section>
}
