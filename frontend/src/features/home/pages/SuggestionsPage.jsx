import { useState } from 'react'
import { Link } from 'react-router-dom'
import { ChevronRight } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Skeleton } from '@/components/ui/loading'
import { HomePagination } from '@/components/home/HomeBriefing'
import SuggestionUrgencyBadge from '@/components/home/SuggestionUrgencyBadge'
import { isSetSuggestion } from '@/utils/suggestion'
import { useHomeScope, useHomeSuggestions } from '@/features/home/queries'
import { SUGGESTION_TYPE_LABEL, labelOf, statusText, suggestionLink } from '@/features/home/homeAnalysisModel'

/**
 * 13 AI 운영 제안 전체보기 (UF-06, #368)
 *   결정 대기 발주 · 쿠폰 · 메뉴 제안 목록 (GET …/agent/suggestions). 각 제안 화면으로 이동만 하고 실행하지 않는다
 * 회원 · 세션 · 매장이 바뀌면 처음부터 다시 그린다 (이전 매장 결과를 섞지 않는다)
 */
export default function SuggestionsPage() {
  const scope = useHomeScope()
  return <SuggestionsContent key={`${scope.memberId}:${scope.sessionEpoch}:${scope.storeId}`} scope={scope} />
}

function SuggestionsContent({ scope }) {
  const [page, setPage] = useState(0)
  const suggestions = useHomeSuggestions(page)
  const visibleSuggestions = (suggestions.data?.content ?? []).filter((suggestion) => !isSetSuggestion(suggestion))
  const canRead = Boolean(scope.memberId && scope.storeId)

  return <Screen title="AI 운영 제안">
    {!canRead ? <p className="rounded-card border border-line p-5 text-label text-ink-sub">{scope.memberId ? '매장을 먼저 선택해 주세요.' : '로그인 후 확인할 수 있어요.'}</p>
      : <div className="flex flex-col gap-5">
        <section aria-labelledby="pending-suggestions-title" className="flex flex-col gap-3">
          <h2 id="pending-suggestions-title" className="text-label font-bold text-ink">결정을 기다리는 제안</h2>
          {suggestions.isPending ? <div role="status" aria-label="제안 목록을 불러오는 중이에요"><Skeleton className="h-20 w-full" /></div>
            : suggestions.isError ? <div role="alert" className="flex flex-wrap items-center gap-2 text-caption text-danger"><span>{suggestions.error.message}</span><button type="button" onClick={() => suggestions.refetch()} className="min-h-11 font-bold text-woori-deep">다시 불러오기</button></div>
              : <>
                {!visibleSuggestions.length && <p className="rounded-input bg-surface-muted p-4 text-label text-ink-sub">표시할 운영 제안이 없습니다.</p>}
                <ul aria-label="결정을 기다리는 제안" className="flex flex-col gap-2">
                  {visibleSuggestions.map((s) => <li key={s.suggestionId}><SuggestionRow suggestion={s} /></li>)}
                </ul>
                <HomePagination label="제안" page={suggestions.data} onPage={setPage} />
              </>}
        </section>
      </div>}
  </Screen>
}

function SuggestionRow({ suggestion }) {
  const to = suggestionLink(suggestion.suggestionType, suggestion.suggestionId)
  const body = <div className="min-w-0 flex-1">
    <span className="flex flex-wrap items-center gap-1.5 text-[11px]">
      <SuggestionUrgencyBadge urgency={suggestion.urgency} />
      <span className="font-bold text-woori-deep">{labelOf(SUGGESTION_TYPE_LABEL, suggestion.suggestionType)}</span>
      <span className="text-ink-sub">· {statusText(suggestion.status)}</span>
    </span>
    <span className="mt-1 block text-label font-bold text-ink">{suggestion.title}</span>
  </div>
  return to
    ? <Link to={to} className="flex min-h-14 items-center gap-2 rounded-input border border-line px-3 py-2 hover:bg-woori-tint">{body}<ChevronRight size={16} aria-hidden="true" className="shrink-0 text-woori-deep" /></Link>
    : <div className="flex rounded-input border border-line px-3 py-2">{body}</div>
}
