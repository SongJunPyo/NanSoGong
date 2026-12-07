import { useEffect, useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { ChevronDown, Sparkles } from 'lucide-react'
import { Card } from '@/components/common/ui'
import { SkeletonCard } from '@/components/ui/loading'
import { Sheet } from '@/components/ui/sheet'
import AiThinking from '@/components/common/AiThinking'
import { useNewMenuSuggest, useNewMenuSuggestions } from '../queries'
import { useAiJobNoticeStore } from '@/store/useAiJobNoticeStore'
import { newMenuFailureMessage } from '../menuModel'
import MenuSuggestionDetail from './MenuSuggestionDetail'
import MenuRecommendationFlow from './MenuRecommendationFlow'
import MenuRecommendationCard from './MenuRecommendationCard'
import MenuRecommendationSheet from './MenuRecommendationSheet'

const ACTION = 'inline-flex min-h-8 shrink-0 items-center justify-center gap-1 rounded-lg bg-white px-2 text-[11px] font-bold text-woori-deep shadow-sm hover:bg-woori-deep hover:text-white focus-visible:outline-2 focus-visible:outline-woori-blue'

/** 선택 → 요청 → 서버 진행 → 결과를 하나의 팝업에서 표시한다. 닫거나 화면을 떠나도 진행을 취소하지 않고, 끝나면 AI 도우미가 알린다 (AiJobAlerts). */
export default function MenuRecommendSection() {
  const list = useNewMenuSuggestions()
  const suggest = useNewMenuSuggest()
  const [step, setStep] = useState('DIRECTION')
  const [openId, setOpenId] = useState(null)
  const [listOpen, setListOpen] = useState(false)
  const [recommendationOpen, setRecommendationOpen] = useState(false)
  const actionRef = useRef(null)
  const setMenuSheetOpen = useAiJobNoticeStore((state) => state.setMenuSheetOpen)
  // 팝업이 열려 있으면 결과를 팝업이 보여 주므로 AI 도우미 알림을 띄우지 않는다 (닫거나 화면을 떠나면 알린다)
  useEffect(() => {
    setMenuSheetOpen(recommendationOpen)
    return () => setMenuSheetOpen(false)
  }, [recommendationOpen, setMenuSheetOpen])
  const failed = ['FAILED', 'CANCELED', 'SUPERSEDED'].includes(suggest.status)
  const showRecommendation = (request) => {
    setRecommendationOpen(true)
    if (request && !suggest.running) suggest.start(request)
  }
  return <section aria-label="AI 신메뉴 추천" className="flex min-w-0 flex-col gap-4">
    <div id="ai-menu-recommendations" tabIndex={-1} className="assistant-guidance-area flex min-w-0 items-center justify-between gap-2 rounded-card bg-woori-tint p-4 outline-none">
      <p className="min-w-0 text-[13px] font-semibold text-ink">새로운 메뉴를 구성해 보세요.</p>
      <button ref={actionRef} type="button" aria-haspopup="dialog" aria-expanded={recommendationOpen} onClick={() => setRecommendationOpen(true)} className={ACTION}><Sparkles size={14} aria-hidden="true" />AI 신메뉴 추천</button>
    </div>
    <section aria-labelledby="menu-suggestion-list" className="flex flex-col gap-2">
      <div className="flex items-center justify-between gap-3"><h3 id="menu-suggestion-list" className="text-h2 font-bold text-ink">받은 추천</h3>{list.data?.length > 1 && <button type="button" onClick={() => setListOpen(!listOpen)} aria-expanded={listOpen} aria-controls="menu-suggestion-items" className="inline-flex min-h-8 items-center gap-1 rounded-lg px-2 text-caption font-bold text-woori-deep hover:bg-surface-muted">{listOpen ? '접기' : '더보기'}<ChevronDown size={15} aria-hidden="true" className={listOpen ? 'rotate-180' : ''} /></button>}</div>
      <div id="menu-suggestion-items">{list.isPending ? <SkeletonCard lines={2} /> : list.error ? <Card tone="warn"><p role="alert" className="text-caption text-danger">{list.error.message}</p><button type="button" onClick={() => list.refetch()} className={ACTION}>다시 불러오기</button></Card> : !list.data?.length ? <p className="py-3 text-caption text-ink-sub">아직 받은 추천이 없어요.</p> : <div className="flex flex-col">{list.data.slice(0, listOpen ? undefined : 1).map((row) => <MenuRecommendationCard key={row.suggestionId} suggestionId={row.suggestionId} summary={row} compact onOpen={setOpenId} />)}</div>}</div>
    </section>
    <MenuRecommendationSheet open={recommendationOpen} onOpenChange={setRecommendationOpen} onCloseAutoFocus={(event) => { event.preventDefault(); actionRef.current?.focus() }}>
      <div className="flex flex-col gap-4 py-2">
        <div hidden={suggest.running || Boolean(suggest.suggestionId)}><MenuRecommendationFlow step={step} onStep={setStep} suggest={suggest} onRecommend={showRecommendation} /></div>
        {suggest.running && <div role="status" className="flex min-h-60 items-center justify-center"><AiThinking state={['STARTING', 'PENDING'].includes(suggest.status) ? 'working' : 'composing'} size={64} showLabel label="선택한 조건으로 신메뉴를 추천하고 있어요." className="text-center" /></div>}
        {failed && <div role="alert" className="rounded-input bg-danger-bg p-3 text-caption text-danger"><p>{newMenuFailureMessage(suggest.job?.errorCode)}</p>{['INSUFFICIENT_DATA', 'FOCUS_UNKNOWN_ITEM'].includes(suggest.job?.errorCode) && <Link to="/inventory/items/new/edit" className="font-bold underline">재고 품목 등록</Link>}</div>}
        {suggest.error && <p role="alert" className="text-caption text-danger">{suggest.error.message}</p>}
        {suggest.suggestionId && <><div className="flex items-center justify-between"><p role="status" className="text-caption font-bold text-woori-deep">추천이 도착했어요</p><button type="button" onClick={() => { suggest.reset(); setStep('DIRECTION') }} className={ACTION}>다시 선택</button></div><MenuSuggestionDetail key={suggest.suggestionId} suggestionId={suggest.suggestionId} /></>}
      </div>
    </MenuRecommendationSheet>
    <Sheet open={Boolean(openId)} onOpenChange={(open) => { if (!open) setOpenId(null) }} title="AI 신메뉴 추천">{openId && <MenuSuggestionDetail key={openId} suggestionId={openId} />}</Sheet>
  </section>
}
