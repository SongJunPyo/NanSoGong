import { Sparkles } from 'lucide-react'
import HomeAiPreview from './HomeAiPreview'
import { useHomeShortages, useHomeSuggestionGroups } from '@/features/home/queries'

export function HomePagination({ label, page, onPage }) {
  if (!page || (page.totalPages <= 1 && page.number === 0)) return null
  return <nav aria-label={`${label} 페이지`} className="flex items-center justify-end gap-2 text-caption text-ink-sub">
    <button type="button" disabled={page.number === 0} onClick={() => onPage(Math.max(0, page.number - 1))} className="min-h-11 rounded-lg px-2 hover:bg-surface-muted disabled:opacity-40">이전</button>
    <span>{page.number >= page.totalPages ? '목록이 변경됐어요.' : `${page.number + 1} / ${page.totalPages}`}</span>
    <button type="button" disabled={page.last} onClick={() => onPage(page.number + 1)} className="min-h-11 rounded-lg px-2 hover:bg-surface-muted disabled:opacity-40">다음</button>
  </nav>
}

/** 발주·메뉴·쿠폰 세 유형의 운영 제안만 표시한다. */
export default function HomeBriefing() {
  const shortages = useHomeShortages()
  const suggestionQueries = useHomeSuggestionGroups()
  return <section aria-labelledby="home-briefing-title" aria-busy={Object.values(suggestionQueries).some((item) => item.isFetching) || shortages.isFetching} className="assistant-guidance-area flex min-w-0 flex-col gap-3 rounded-card border border-line bg-white p-5">
      <h2 id="home-briefing-title" className="flex items-center gap-2 text-h2 font-bold text-ink"><Sparkles size={22} aria-hidden="true" className="shrink-0 text-woori-blue" />AI 운영 제안</h2>
      <HomeAiPreview queries={suggestionQueries} shortages={shortages} />
    </section>
}
