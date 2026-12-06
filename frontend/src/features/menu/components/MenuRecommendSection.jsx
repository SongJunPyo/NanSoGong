import { useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { ChevronDown, Sparkles } from 'lucide-react'
import { Card } from '@/components/common/ui'
import { SkeletonCard } from '@/components/ui/loading'
import { Sheet } from '@/components/ui/sheet'
import AiThinking from '@/components/common/AiThinking'
import { useNewMenuSuggest, useNewMenuSuggestions } from '@/features/menu/queries'
import { newMenuFailureMessage } from '@/features/menu/menuModel'
import MenuSuggestionDetail from '@/features/menu/components/MenuSuggestionDetail'
import MenuRecommendationFlow from './MenuRecommendationFlow'
import MenuRecommendationCard from './MenuRecommendationCard'
import MenuRecommendationSheet from './MenuRecommendationSheet'

const RUNNING_TEXT = {
  STARTING: '추천을 요청하고 있어요…',
  PENDING: 'AI 작업을 접수했어요. 곧 시작해요…',
  RUNNING: 'AI가 매장 재료 · 판매 · 트렌드를 보고 신메뉴를 고르고 있어요…',
  WAITING_AUTH: 'AI 작업이 확인을 기다리고 있어요.',
}
const SECONDARY = 'inline-flex h-8 items-center justify-center rounded-lg border border-line bg-white px-3 text-[12px] font-bold text-ink hover:bg-surface-muted focus-visible:outline-2 focus-visible:outline-woori-blue disabled:opacity-50'


/** 메뉴 관리 상단의 신메뉴 추천 · 받은 추천. 기존 요청·상세·메뉴 추가 흐름을 유지한다. */
export default function MenuRecommendSection() {
  const list = useNewMenuSuggestions()
  const suggest = useNewMenuSuggest()
  const [step, setStep] = useState('DIRECTION')
  const [openId, setOpenId] = useState(null)
  const [shownId, setShownId] = useState(null)
  const [listOpen, setListOpen] = useState(false)
  const [recommendationOpen, setRecommendationOpen] = useState(false)
  const actionRef = useRef(null)
  // 추천이 끝나면 결과 카드를 보여 준다. 상세는 사장님이 눌러 연다.
  if (suggest.suggestionId && suggest.suggestionId !== shownId) {
    setShownId(suggest.suggestionId)
    setStep('RESULT')
  }
  const failed = suggest.status === 'FAILED' || suggest.status === 'CANCELED'
  const showRecommendation = (request) => {
    setRecommendationOpen(true)
    if (request && !suggest.running) suggest.start(request)
  }
  const openSuggestion = (id) => {
    setRecommendationOpen(false)
    setOpenId(id)
  }

  return (
    <section aria-label="AI 신메뉴 추천" className="flex min-w-0 flex-col gap-5">
      <h2 className="flex items-center gap-2 text-h2 font-bold text-ink"><Sparkles size={18} aria-hidden="true" className="text-woori-deep" />AI 신메뉴 추천</h2>

      <div id="ai-menu-recommendations" tabIndex={-1} className="scroll-mt-32 outline-none">
        <MenuRecommendationFlow step={step} onStep={setStep} suggest={suggest} onRecommend={showRecommendation} actionRef={actionRef} recommendationOpen={recommendationOpen} />
      </div>

      {step !== 'RESULT' && <section aria-labelledby="menu-suggestion-list" className="flex flex-col gap-3">
        <div className="flex items-center justify-between gap-3">
          <h2 id="menu-suggestion-list" className="text-h2 font-bold text-ink">받은 추천</h2>
          {list.data?.length > 1 && <button type="button" onClick={() => setListOpen(!listOpen)} aria-expanded={listOpen} aria-controls="menu-suggestion-items" className="inline-flex min-h-11 items-center gap-1 rounded-lg px-2 text-caption font-bold text-woori-deep hover:bg-white/70 focus-visible:outline-2 focus-visible:outline-woori-blue">{listOpen ? '접기' : '더보기'}<ChevronDown size={16} aria-hidden="true" className={`transition-transform ${listOpen ? 'rotate-180' : ''}`} /></button>}
        </div>
        <div id="menu-suggestion-items">
        {list.isPending ? <SkeletonCard lines={3} />
          : list.error ? <Card tone="warn"><p role="alert" className="text-label text-danger">{list.error.message}</p><button type="button" onClick={() => list.refetch()} className={SECONDARY}>다시 불러오기</button></Card>
            : list.data.length === 0 ? <Card gap="gap-2" pad="p-5"><p className="text-body font-bold text-ink">아직 받은 추천이 없어요</p></Card>
              : <div className="flex flex-col">{list.data.slice(0, listOpen ? undefined : 1).map((row) => <MenuRecommendationCard key={row.suggestionId} suggestionId={row.suggestionId} summary={row} compact onOpen={setOpenId} />)}</div>}
        </div>
      </section>}

      <MenuRecommendationSheet open={recommendationOpen} onOpenChange={setRecommendationOpen} onCloseAutoFocus={(event) => {
        event.preventDefault()
        if (!openId) actionRef.current?.focus()
      }}>
        <div className="flex flex-col gap-4 py-2">
          {suggest.running && <>
            <p role="status" className="rounded-input bg-woori-deep px-4 py-3 text-center text-caption font-bold text-white">{RUNNING_TEXT[suggest.status] ?? '추천을 만들고 있어요…'}</p>
            <div className="flex justify-center py-4"><AiThinking state={['STARTING', 'PENDING'].includes(suggest.status) ? 'working' : 'composing'} size={64} showLabel label="매장 재료·판매·트렌드를 살펴보고 있어요. 잠시 기다려 주세요." className="text-center" /></div>
          </>}
          {failed && <div role="alert" className="flex flex-col gap-2 rounded-input bg-danger-bg p-3 text-caption text-danger"><p>{newMenuFailureMessage(suggest.job?.errorCode)}</p>{['INSUFFICIENT_DATA', 'FOCUS_UNKNOWN_ITEM'].includes(suggest.job?.errorCode) && <Link to="/inventory/items/new/edit" className="font-bold underline">재고 품목 등록하러 가기</Link>}</div>}
          {suggest.error && <p role="alert" className="text-caption text-danger">{suggest.error.message}</p>}
          {suggest.suggestionId && <><p role="status" className="text-caption font-bold text-ink">추천이 도착했어요.</p><MenuRecommendationCard suggestionId={suggest.suggestionId} onOpen={openSuggestion} /></>}
          {!suggest.running && !suggest.suggestionId && <button type="button" onClick={() => setRecommendationOpen(false)} className={`${SECONDARY} self-start`}>조건으로 돌아가기</button>}
        </div>
      </MenuRecommendationSheet>
      <Sheet open={Boolean(openId)} onOpenChange={(open) => { if (!open) setOpenId(null) }} title="AI 신메뉴 추천" >
        {openId && <MenuSuggestionDetail key={openId} suggestionId={openId} />}
      </Sheet>
    </section>
  )
}
