import { ArrowRight } from 'lucide-react'
import { won } from '@/lib/format'
import { useMenuSearchTrends, useNewMenuSuggestion } from '../queries'
import { SUGGESTION_COST_STATUS } from '../menuModel'
import { recommendationMode, twoWeekTrends } from '../menuRecommendationModel'

/** 추천 순위·금액을 만들지 않고 한 작업이 만든 후보와 지금 서버가 계산한 가격을 보여 준다. */
export default function MenuRecommendationCard({ suggestionId, summary, onOpen, compact = false }) {
  const query = useNewMenuSuggestion(suggestionId)
  const detail = query.data
  const mode = recommendationMode(detail)
  const trends = useMenuSearchTrends(detail?.keywords, { enabled: mode === 'TREND' })
  const trend = twoWeekTrends(trends.data, trends.data?.startDate)[0]
  return <article className={`relative flex min-w-0 flex-col rounded-card border border-woori-deep/30 bg-white ${compact ? 'gap-1.5 p-3 pr-11' : 'gap-3 p-4 sm:p-5'}`}>
    <div className={`flex flex-wrap items-center justify-between gap-2 font-bold text-woori-deep ${compact ? 'text-[10px]' : 'text-caption'}`}><span>{mode === 'STOCK' ? '보유 재료 활용 추천' : mode === 'TREND' ? '검색 트렌드 추천' : 'AI 신메뉴 추천'}</span>{(detail?.addedMenuId ?? summary?.addedMenuId) && <span className="rounded-md bg-surface-muted px-2 py-1 text-ink-sub">추가됨</span>}</div>
    <h3 className={`leading-snug font-bold text-ink ${compact ? 'text-[15px]' : 'text-[18px]'}`}>{detail?.menuName ?? summary?.menuName ?? '추천 메뉴'}</h3>
    {(detail?.reason || summary?.reason || detail?.description) && <p className={compact ? 'line-clamp-1 text-[11px] leading-relaxed text-ink-sub' : 'line-clamp-2 text-caption leading-relaxed text-ink-sub'}>{detail?.reason || summary?.reason || detail?.description}</p>}
    {query.isPending ? <p role="status" className="text-caption text-ink-sub">원가와 판매가를 확인하고 있어요…</p>
      : query.error ? <p role="alert" className="text-caption text-danger">{query.error.message}<button type="button" onClick={() => query.refetch()} className="ml-2 min-h-11 font-bold text-woori-deep underline">다시 조회</button></p>
        : <>
          <dl className={compact ? 'flex flex-wrap items-center gap-x-4 gap-y-1' : `grid gap-3 ${mode === 'TREND' ? 'grid-cols-3' : 'grid-cols-2'}`}>
            {mode === 'TREND' && <div className={compact ? 'inline-flex items-baseline gap-1.5' : 'min-w-0'}><dt className="text-[11px] text-ink-sub">검색 관심도</dt><dd className={`num font-bold text-woori-deep ${compact ? 'text-[12px]' : 'mt-1 text-label'}`}>{trend?.changeRate != null ? `${trend.changeRate >= 0 ? '+' : ''}${trend.changeRate.toFixed(1)}%` : '확인 불가'}</dd></div>}
            <div className={compact ? 'inline-flex items-baseline gap-1.5' : 'min-w-0'}><dt className="text-[11px] text-ink-sub">원가율</dt><dd className={`num font-bold text-ink ${compact ? 'text-[12px]' : 'mt-1 text-label'}`}>{detail.suggestedCostRate == null ? '확인 불가' : `${Number(detail.suggestedCostRate)}%`}</dd></div>
            <div className={compact ? 'inline-flex items-baseline gap-1.5' : 'min-w-0'}><dt className="text-[11px] text-ink-sub">판매가</dt><dd className={`num font-bold text-ink ${compact ? 'text-[12px]' : 'mt-1 text-label'}`}>{detail.suggestedPrice == null ? '확인 불가' : `${won(Number(detail.suggestedPrice))}원`}</dd></div>
          </dl>
          {detail.costStatus !== 'COMPLETE' && <p className="text-[11px] text-warning">{SUGGESTION_COST_STATUS[detail.costStatus] ?? '원가 확인이 필요해요.'}</p>}
          {mode === 'TREND' && <p className="text-[10px] leading-relaxed text-ink-sub">{trends.data?.mock ? '검색 예시 데이터' : trends.error ? '검색 자료를 불러오지 못했어요.' : `검색어 ${trend?.keyword ?? '확인 중'} · 최근 7일과 이전 7일의 상대 관심도 비교`}</p>}
        </>}
    <button type="button" onClick={() => onOpen(suggestionId)} aria-label={compact ? `${detail?.menuName ?? summary?.menuName ?? '추천 메뉴'} 자세히 보기` : undefined} className={compact ? 'absolute top-1/2 right-2 grid size-9 -translate-y-1/2 place-items-center rounded-lg text-woori-deep hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-woori-blue' : 'inline-flex min-h-11 items-center gap-1.5 self-start rounded-lg text-caption font-bold text-woori-deep focus-visible:outline-2 focus-visible:outline-woori-blue'}>{!compact && '자세히 보기'}<ArrowRight size={16} aria-hidden="true" /></button>
  </article>
}
