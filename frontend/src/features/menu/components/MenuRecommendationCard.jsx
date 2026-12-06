import { ArrowRight } from 'lucide-react'
import { useNewMenuSuggestion } from '../queries'

/** 추천 카드는 메뉴 이름·짧은 설명만 표시하고 상세 화면으로 연결한다. */
export default function MenuRecommendationCard({ suggestionId, summary, onOpen, compact = false }) {
  const query = useNewMenuSuggestion(suggestionId)
  const detail = query.data
  const name = detail?.menuName ?? summary?.menuName ?? '추천 메뉴'
  const description = detail?.description || detail?.reason || summary?.reason
  return <article className={`relative flex min-w-0 flex-col ${compact ? 'gap-1 border-b border-line py-3 pr-10 last:border-b-0' : 'gap-3 rounded-card border border-line bg-white p-5'}`}>
    <h3 className={`leading-snug font-bold text-ink ${compact ? 'truncate text-label' : 'text-[17px]'}`}>{name}</h3>
    {description && <p className={compact ? 'line-clamp-1 text-caption leading-relaxed text-ink-sub' : 'line-clamp-2 text-caption leading-relaxed text-ink-sub'}>{description}</p>}
    {query.isPending && !summary && <p role="status" className="text-caption text-ink-sub">추천을 불러오고 있어요…</p>}
    {query.error && <p role="alert" className="text-caption text-danger">{query.error.message}<button type="button" onClick={() => query.refetch()} className="ml-2 min-h-8 font-bold text-woori-deep underline">다시 조회</button></p>}
    <button type="button" onClick={() => onOpen(suggestionId)} aria-label={`${name} 자세히 보기`} className={compact ? 'absolute top-1/2 right-2 grid size-9 -translate-y-1/2 place-items-center rounded-lg text-woori-deep hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-woori-blue' : 'inline-flex min-h-8 items-center gap-1.5 self-start rounded-lg text-caption font-bold text-woori-deep focus-visible:outline-2 focus-visible:outline-woori-blue'}>{!compact && '자세히 보기'}<ArrowRight size={16} aria-hidden="true" /></button>
  </article>
}
