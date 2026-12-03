import { useEffect, useState } from 'react'
import { Card, KV, Pill } from '@/components/common/ui'
import { Sheet } from '@/components/ui/sheet'
import { won } from '@/lib/format'
import { suggestionStatusLabel } from '@/utils/suggestion'
import { useMenuSuggestionReview } from '../queries'
import { menuSuggestionId, menuSuggestionReviewTarget } from '../menuSuggestionReviewModel'
import MenuSuggestionDetail from './MenuSuggestionDetail'
import { MenuImproveSuggestionDetail } from './MenuImproveDetail'

function SavedSuggestion({ suggestion }) {
  const payload = suggestion.payload ?? {}
  const components = Array.isArray(payload.componentNames) ? payload.componentNames.filter((name) => typeof name === 'string') : []
  const hours = Array.isArray(payload.hours) ? payload.hours.filter((hour) => typeof hour === 'string') : []
  const price = typeof payload.price === 'number' && Number.isFinite(payload.price) && payload.price >= 0 ? payload.price : null
  return <div className="flex flex-col gap-3">
    <Card tone="line" gap="gap-3" pad="p-4">
      <div className="flex flex-wrap gap-2"><Pill tone="gray">{suggestionStatusLabel(suggestion.status)}</Pill><Pill tone="gray">버전 {suggestion.version}</Pill></div>
      <h3 className="text-body font-bold text-ink">{suggestion.title}</h3>
      {suggestion.summary && <p className="text-label text-ink-sub">{suggestion.summary}</p>}
      {typeof payload.name === 'string' && <KV label="제안 메뉴" value={payload.name} />}
      {price !== null && <KV label="제안 당시 판매가" value={`${won(price)}원`} />}
      {components.length > 0 && <KV label="구성" value={components.join(' · ')} />}
      {typeof payload.baseMenuName === 'string' && <KV label="기본 메뉴" value={payload.baseMenuName} />}
      {hours.length > 0 && <KV label="제안 시간" value={hours.join(' ~ ')} />}
      {typeof suggestion.evidence?.basis === 'string' && <p className="text-caption text-ink-sub">근거: {suggestion.evidence.basis}</p>}
    </Card>
    <p className="rounded-input bg-woori-tint p-3 text-label text-ink-sub">저장 당시의 메뉴 아이디어예요. 메뉴로 추가하려면 레시피와 원가를 별도로 확인해 주세요.</p>
  </div>
}

export function MenuSuggestionReviewDetail({ suggestionId, storeId }) {
  const query = useMenuSuggestionReview(suggestionId)
  if (query.isPending) return <p role="status" className="py-6 text-center text-label text-ink-sub">메뉴 추천을 불러오고 있어요…</p>
  if (query.error) return <div className="flex flex-col gap-2"><p role="alert" className="text-label text-danger">{query.error.message}</p><button type="button" onClick={() => query.refetch()} className="min-h-11 self-start px-2 text-label font-bold text-woori-deep">다시 불러오기</button></div>
  const target = menuSuggestionReviewTarget(query.data, storeId)
  if (target.kind === 'NEW') return <MenuSuggestionDetail suggestionId={suggestionId} />
  if (target.kind === 'IMPROVE') return <MenuImproveSuggestionDetail menuId={target.menuId} suggestionId={suggestionId} />
  return <SavedSuggestion suggestion={query.data} />
}

/** URL로 지정한 제안은 목록과 독립적으로 연다. 회원·세션·매장을 바꾸면 다시 열지 않는다. */
export default function MenuLinkedSuggestion({ rawId, scope, storeId, onClose }) {
  const [entry, setEntry] = useState({ scope, dismissed: false })
  if (scope !== entry.scope && !entry.dismissed) setEntry({ ...entry, dismissed: true })
  useEffect(() => {
    if (scope !== entry.scope) onClose()
  }, [scope, entry.scope, onClose])
  const open = !entry.dismissed && scope === entry.scope
  const suggestionId = menuSuggestionId(rawId)
  return <Sheet open={open} onOpenChange={(value) => { if (!value) { setEntry({ ...entry, dismissed: true }); onClose() } }} title="메뉴 추천 검토" description="매출 분석에서 제안한 메뉴의 내용과 근거를 확인해요.">
    {open && (suggestionId ? <MenuSuggestionReviewDetail suggestionId={suggestionId} storeId={storeId} /> : <p role="alert" className="text-label text-danger">메뉴 추천 번호가 올바르지 않아요.</p>)}
  </Sheet>
}
