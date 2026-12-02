import { Link } from 'react-router-dom'
import { CircleAlert } from 'lucide-react'
import { Card, H2, P, Pill } from '@/components/common/ui'
import { actionLink, actionTypeLabel, causeKind, filterAnalysisActions, formatAnalysisAsOf, formatAnalysisFinishedAt, missingLabels, suggestionStatusLabel } from '../salesAnalysisModel'

/** 기존 보고서와 요약 팝업에서 같은 근거·누락·검토 경로를 표시한다. */
export function SalesAnalysisReport({ result, finishedAt, stale, rerunning, includeActions = true }) {
  const missing = missingLabels(result.missing)
  return (
    <div className="flex flex-col gap-3">
      {stale && (
        <Card tone="amber" gap="gap-1" pad="p-4">
          <p className="flex items-start gap-2 text-label font-bold text-ink"><CircleAlert size={16} aria-hidden="true" className="mt-0.5 shrink-0 text-warning" />분석한 뒤 매출 · 비용 자료가 바뀌었어요</p>
          <p className="pl-6 text-caption text-ink-sub">{rerunning ? '새 분석이 끝나면 지금 자료로 바뀌어요.' : '지금 자료로 보려면 다시 분석해 주세요.'}</p>
        </Card>
      )}

      <Card tone="line" gap="gap-2.5" pad="p-4 sm:p-5">
        <H2>원인 분석</H2>
        {result.causes.length === 0 ? <P>설명할 만한 변화를 찾지 못했어요.</P> : result.causes.map((cause, index) => {
          const kind = causeKind(cause.kind)
          // 원인에는 서버 id 가 없다. 같은 문구가 두 번 와도 겹치지 않게 순서를 섞는다
          return (
            <Card key={`${index}:${cause.kind}:${cause.observed}`} tone={kind.tone} gap="gap-1" pad="p-4">
              <Pill tone={cause.kind === 'OBSERVED' ? 'blue' : 'gray'}>{kind.label}</Pill>
              <p className="text-body font-bold text-ink">{cause.observed}</p>
              <p className="text-caption text-ink-sub">{cause.basis}</p>
            </Card>
          )
        })}
      </Card>

      {includeActions && <Card tone="line" gap="gap-2.5" pad="p-4 sm:p-5">
        <H2>매출에 따른 운영 제안</H2>
        <SalesAnalysisActions actions={result.actions} />
      </Card>}

      {missing.length > 0 && (
        <Card tone="amber" gap="gap-1.5" pad="p-4">
          <p className="text-label font-bold text-ink">분석에 부족했던 자료</p>
          <ul className="flex list-disc flex-col gap-1 pl-5 text-caption text-ink-sub">{missing.map((line) => <li key={line}>{line}</li>)}</ul>
          <Link to="/sales/costs/manage" className="min-h-11 self-start content-center text-label font-bold text-woori-deep hover:underline">비용 관리 · 월별 확인 ›</Link>
        </Card>
      )}
      <p className="text-caption text-ink-sub">{[finishedAt && formatAnalysisFinishedAt(finishedAt), formatAnalysisAsOf(result.dataAsOf)].filter(Boolean).join(' · ')}. 관측된 변화를 정리한 것이며 원인이나 효과를 확정하지 않아요.</p>
    </div>
  )
}

export function SalesAnalysisActions({ actions, category = 'ALL' }) {
  const filtered = filterAnalysisActions(actions, category)
  return <div className="flex flex-col gap-3">
    {!filtered.length && <P>{category === 'ALL' ? '지금 권할 운영 제안이 없어요.' : '이 분류의 운영제안은 아직 없어요.'}</P>}
    {filtered.map((action, index) => {
      const link = actionLink(action)
      const status = suggestionStatusLabel(action.suggestionStatus)
      return <Card key={`${index}:${action.type}:${action.title}`} tone="line" gap="gap-1.5" pad="p-4">
        <div className="flex flex-wrap gap-1.5"><Pill tone="deep">{actionTypeLabel(action.type)}</Pill>{status && <Pill tone="gray">{status}</Pill>}</div>
        <p className="text-body font-bold text-ink">{action.title}</p>
        <p className="text-caption text-ink-sub">{action.reason}</p>
        {link && <Link to={link.to} className="min-h-11 self-start content-center rounded-lg px-1 text-label font-bold text-woori-deep hover:underline focus-visible:outline-2 focus-visible:outline-woori-blue">{link.label} ›</Link>}
      </Card>
    })}
    <p className="text-caption text-ink-sub">AI 제안은 참고용이에요. 발주 · 프로모션 · 메뉴는 각 화면에서 사장님이 확인하고 정해요.</p>
  </div>
}
