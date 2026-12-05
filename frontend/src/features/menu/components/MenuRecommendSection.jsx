import { useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { ChevronDown, Sparkles } from 'lucide-react'
import { Card } from '@/components/common/ui'
import { SkeletonCard } from '@/components/ui/loading'
import { Sheet } from '@/components/ui/sheet'
import { toast } from '@/components/ui/toast'
import AiThinking from '@/components/common/AiThinking'
import { useMenuActions, useMenuSetting, useNewMenuSuggest, useNewMenuSuggestions } from '@/features/menu/queries'
import { newMenuFailureMessage, targetCostRateError } from '@/features/menu/menuModel'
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


/** 목표 원가율 (추천 판매가 계산 기준). 정하지 않았으면 서버 기본값 30% */
function TargetCostRate() {
  const setting = useMenuSetting()
  const action = useMenuActions()
  const [editing, setEditing] = useState(null)
  const [error, setError] = useState('')
  const save = async () => {
    const message = targetCostRateError(editing)
    if (message) { setError(message); return }
    const rate = Number(String(editing).trim())
    setError('')
    try { await action.mutateAsync((api, storeId) => api.updateMenuSetting(storeId, rate)); setEditing(null); toast('목표 원가율을 저장했어요.') }
    catch (err) { setError(err.message) }
  }
  if (setting.error) return <p role="alert" className="text-caption text-danger">{setting.error.message}</p>
  if (!setting.data) return null
  return (
    <aside aria-label="추천 판매가 기준 설정" className="rounded-xl border border-line bg-white/70 px-3 py-2.5">
    <div className={editing === null ? 'flex min-w-0 flex-wrap items-center gap-x-2 gap-y-1 text-[11px] text-ink-sub' : 'flex flex-wrap items-end gap-2 text-[11px] text-ink-sub'}>
      {editing === null
        ? <><span className="min-w-0 leading-relaxed">추천 판매가 기준 목표 원가율 <strong className="whitespace-nowrap text-[12px] text-ink">{Number(setting.data.targetCostRate)}%</strong>{setting.data.isDefault ? ' (기본값)' : ''}</span><button type="button" onClick={() => setEditing(String(Number(setting.data.targetCostRate)))} className="inline-flex min-h-7 shrink-0 items-center whitespace-nowrap rounded-lg px-1 font-bold text-woori-deep underline">바꾸기</button></>
        : <><label className="flex flex-col gap-1">목표 원가율 (%)<input type="number" step="0.01" min="0.01" max="100" value={editing} disabled={action.isPending} onChange={(event) => setEditing(event.target.value)} className="h-8 w-24 rounded-lg border border-line bg-white px-2 text-[12px] text-ink" /></label>
          <button type="button" disabled={action.isPending} aria-busy={action.isPending || undefined} onClick={save} className="inline-flex h-8 items-center justify-center rounded-lg bg-woori-deep px-3 text-[12px] font-bold text-white focus-visible:outline-2 focus-visible:outline-woori-blue disabled:opacity-50">{action.isPending ? '저장 중...' : '저장'}</button>
          <button type="button" disabled={action.isPending} onClick={() => { setEditing(null); setError('') }} className={SECONDARY}>취소</button></>}
      {error && <p role="alert" className="w-full text-danger">{error}</p>}
    </div>
    </aside>
  )
}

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
  const showRecommendation = (focus) => {
    setRecommendationOpen(true)
    if (typeof focus === 'string' && !suggest.running) suggest.start(focus)
  }
  const openSuggestion = (id) => {
    setRecommendationOpen(false)
    setOpenId(id)
  }

  return (
    <section aria-label="AI 신메뉴 추천" className="flex min-w-0 flex-col gap-4 rounded-card border border-woori-blue/20 bg-woori-tint p-4 sm:p-5">
      <div><p className="mb-1 flex items-center gap-1.5 text-caption font-bold text-woori-blue"><Sparkles size={15} aria-hidden="true" />매장 재료 · 판매 · 검색 트렌드 기반</p><h2 className="text-h2 font-bold text-ink">AI 신메뉴 추천</h2><p className="mt-2 text-label text-ink-sub">지금 가진 재료를 우선 쓰는 신메뉴와 레시피 초안을 추천받고, 확인한 뒤 바로 메뉴로 추가해요.</p></div>

      <div id="ai-menu-recommendations" tabIndex={-1} className="scroll-mt-32 outline-none">
        <MenuRecommendationFlow step={step} onStep={setStep} suggest={suggest} onRecommend={showRecommendation} actionRef={actionRef} recommendationOpen={recommendationOpen} />
      </div>
      <TargetCostRate />

      {step !== 'RESULT' && <section aria-labelledby="menu-suggestion-list" className="flex flex-col gap-3">
        <div className="flex items-center justify-between gap-3">
          <h2 id="menu-suggestion-list" className="text-h2 font-bold text-ink">받은 추천</h2>
          {list.data?.length > 1 && <button type="button" onClick={() => setListOpen(!listOpen)} aria-expanded={listOpen} aria-controls="menu-suggestion-items" className="inline-flex min-h-11 items-center gap-1 rounded-lg px-2 text-caption font-bold text-woori-deep hover:bg-white/70 focus-visible:outline-2 focus-visible:outline-woori-blue">{listOpen ? '접기' : '더보기'}<ChevronDown size={16} aria-hidden="true" className={`transition-transform ${listOpen ? 'rotate-180' : ''}`} /></button>}
        </div>
        <div id="menu-suggestion-items">
        {list.isPending ? <SkeletonCard lines={3} />
          : list.error ? <Card tone="warn"><p role="alert" className="text-label text-danger">{list.error.message}</p><button type="button" onClick={() => list.refetch()} className={SECONDARY}>다시 불러오기</button></Card>
            : list.data.length === 0 ? <Card gap="gap-2" pad="p-5"><p className="text-body font-bold text-ink">아직 받은 추천이 없어요</p><p className="text-label text-ink-sub">위에서 추천받기를 누르면 AI가 매장 자료를 보고 신메뉴를 추천해요.</p></Card>
              : <div className="flex flex-col gap-2">{list.data.slice(0, listOpen ? undefined : 1).map((row) => <MenuRecommendationCard key={row.suggestionId} suggestionId={row.suggestionId} summary={row} compact onOpen={setOpenId} />)}</div>}
        </div>
      </section>}
      <p className="text-caption text-ink-sub">추천을 받거나 추가해도 기존 메뉴 · 재고 · 발주 · POS는 바뀌지 않아요.</p>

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
      <Sheet open={Boolean(openId)} onOpenChange={(open) => { if (!open) setOpenId(null) }} title="AI 신메뉴 추천" description="추천 근거와 레시피 초안, 원가를 확인하고 메뉴로 추가할 수 있어요.">
        {openId && <MenuSuggestionDetail key={openId} suggestionId={openId} />}
      </Sheet>
    </section>
  )
}
