import { useState } from 'react'
import { Link, useLocation, useSearchParams } from 'react-router-dom'
import { ChevronRight, Sparkles } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Card, H2, Pill } from '@/components/common/ui'
import { ButtonLoading, SkeletonCard } from '@/components/ui/loading'
import { Sheet } from '@/components/ui/sheet'
import { toast } from '@/components/ui/toast'
import AiThinking from '@/components/common/AiThinking'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import { useMenuActions, useMenuSetting, useNewMenuSuggest, useNewMenuSuggestions, useTrendKeywords } from '@/features/menu/queries'
import { koreaToday, newMenuFailureMessage, pickedTrendKeyword, shownTrendKeywords, targetCostRateError } from '@/features/menu/menuModel'
import MenuTabs from '@/features/menu/components/MenuTabs'
import MenuSuggestionDetail from '@/features/menu/components/MenuSuggestionDetail'
import MenuImproveSection from '@/features/menu/components/MenuImproveSection'
import MenuLinkedSuggestion from '@/features/menu/components/MenuLinkedSuggestion'
import MenuTrendKeywords from '@/features/menu/components/MenuTrendKeywords'
import { withoutMenuSuggestion } from '@/features/menu/menuSuggestionReviewModel'

const RUNNING_TEXT = {
  STARTING: '추천을 요청하고 있어요…',
  PENDING: 'AI 작업을 접수했어요. 곧 시작해요…',
  RUNNING: 'AI가 매장 재료 · 판매 · 트렌드를 보고 신메뉴를 고르고 있어요…',
  WAITING_AUTH: 'AI 작업이 확인을 기다리고 있어요.',
}
const SECONDARY = 'min-h-11 rounded-input border border-line bg-white px-4 text-label font-bold text-ink hover:bg-surface-muted disabled:opacity-50'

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
    <div className="flex flex-wrap items-end gap-2 text-caption text-ink-sub">
      {editing === null
        ? <><span>추천 판매가 기준 목표 원가율 <strong className="text-ink">{Number(setting.data.targetCostRate)}%</strong>{setting.data.isDefault ? ' (기본값)' : ''}</span><button type="button" onClick={() => setEditing(String(Number(setting.data.targetCostRate)))} className="min-h-11 px-2 font-bold text-woori-deep underline">바꾸기</button></>
        : <><label className="flex flex-col gap-1">목표 원가율 (%)<input type="number" step="0.01" min="0.01" max="100" value={editing} onChange={(event) => setEditing(event.target.value)} className="h-11 w-28 rounded-input border border-line px-3 text-label text-ink" /></label>
          <ButtonLoading full={false} className="min-h-11 text-label" loading={action.isPending} loadingText="저장 중..." onClick={save}>저장</ButtonLoading>
          <button type="button" onClick={() => { setEditing(null); setError('') }} className={SECONDARY}>취소</button></>}
      {error && <p role="alert" className="w-full text-danger">{error}</p>}
    </div>
  )
}

/** 회원 · 세션 · 매장이 바뀌면 화면 상태(진행 중 작업 · 열린 추천)를 처음부터 */
export default function MenuRecommendPage() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  const [searchParams, setSearchParams] = useSearchParams()
  const location = useLocation()
  const scope = `${memberId}:${epoch}:${storeId}`
  return <>
    <MenuRecommendContent key={scope} />
    {searchParams.has('suggestionId') && <MenuLinkedSuggestion key={location.key} rawId={searchParams.get('suggestionId')} scope={scope} storeId={storeId} onClose={() => {
      setSearchParams(withoutMenuSuggestion(searchParams), { replace: true })
    }} />}
  </>
}

/**
 * AI 신메뉴 추천 (UF-16 2~5단계): 요청 → 진행 상태 → 추천 근거 · 레시피 초안 · 원가 확인 → 메뉴 추가하기 (승인 대기 없음).
 * 아래에 AI 메뉴 개선 추천(#138, MenuImproveSection)이 이어진다. 세트 추천은 후속 범위라 이 화면에 없다.
 */
function MenuRecommendContent() {
  const list = useNewMenuSuggestions()
  const suggest = useNewMenuSuggest()
  // 추천 방향은 자유 입력 없이 트렌드 키워드 버튼으로만 고른다 (#442). 키워드가 없으면 매장 자료로만 추천한다
  const trends = shownTrendKeywords(useTrendKeywords())
  const [keyword, setKeyword] = useState(null)
  const picked = pickedTrendKeyword(trends, keyword)
  // 목록에서 빠진(조회 실패로 숨긴 것 포함) 선택은 상태에서도 지운다. 같은 키워드가 다시 나타나도 저절로 골라지지 않게 (렌더 중에 맞춘다)
  if (keyword !== null && picked === null) setKeyword(null)
  const [openId, setOpenId] = useState(null)
  const [shownId, setShownId] = useState(null)
  // 새 추천이 끝나면 한 번 열어 준다 (렌더 중에 맞춘다)
  if (suggest.suggestionId && suggest.suggestionId !== shownId) {
    setShownId(suggest.suggestionId)
    setOpenId(suggest.suggestionId)
  }
  const failed = suggest.status === 'FAILED' || suggest.status === 'CANCELED'

  return (
    <Screen title="메뉴" back={false} tab wide compact>
      <MenuTabs />
      <div><p className="mb-1 flex items-center gap-1.5 text-caption font-bold text-woori-blue"><Sparkles size={15} aria-hidden="true" />매장 재료 · 판매 · 검색 트렌드 기반</p><h2 className="text-h2 font-bold text-ink">AI 신메뉴 추천</h2><p className="mt-2 text-label text-ink-sub">지금 가진 재료를 우선 쓰는 신메뉴와 레시피 초안을 추천받고, 확인한 뒤 바로 메뉴로 추가해요.</p></div>

      <div id="ai-menu-recommendations" tabIndex={-1} className="scroll-mt-32 outline-none"><Card tone="line" gap="gap-4" pad="p-4 sm:p-5">
        <H2>추천받기</H2>
        {trends && <MenuTrendKeywords view={trends} picked={picked} onPick={setKeyword} />}
        <p className="text-caption text-ink-sub">{trends ? '키워드를 고르면 그 방향으로, 고르지 않으면 매장 자료로만 추천해요.' : '매장 재료 · 판매 자료로 추천해요.'}</p>
        <ButtonLoading className="assistant-action" loading={suggest.running} loadingText="AI가 추천하는 중..." onClick={() => suggest.start(picked)}><Sparkles size={16} aria-hidden="true" />AI 신메뉴 추천받기</ButtonLoading>
        {suggest.running && <div className="flex flex-col items-center gap-2 py-2"><AiThinking state="composing" showLabel label={RUNNING_TEXT[suggest.status] ?? '추천을 만들고 있어요…'} /></div>}
        {failed && <div role="alert" className="flex flex-col gap-1 rounded-input bg-danger-bg p-3 text-caption text-danger"><p>{newMenuFailureMessage(suggest.job?.errorCode)}</p>{['INSUFFICIENT_DATA', 'FOCUS_UNKNOWN_ITEM'].includes(suggest.job?.errorCode) && <Link to="/inventory/items/new/edit" className="font-bold underline">재고 품목 등록하러 가기</Link>}</div>}
        {suggest.error && <p role="alert" className="text-caption text-danger">{suggest.error.message}</p>}
        <TargetCostRate />
      </Card></div>

      <section aria-labelledby="menu-suggestion-list" className="flex flex-col gap-3">
        <h2 id="menu-suggestion-list" className="text-h2 font-bold text-ink">받은 추천</h2>
        {list.isPending ? <SkeletonCard lines={3} />
          : list.error ? <Card tone="warn"><p role="alert" className="text-label text-danger">{list.error.message}</p><button type="button" onClick={() => list.refetch()} className={SECONDARY}>다시 불러오기</button></Card>
            : list.data.length === 0 ? <Card gap="gap-2" pad="p-5"><p className="text-body font-bold text-ink">아직 받은 추천이 없어요</p><p className="text-label text-ink-sub">위에서 추천받기를 누르면 AI가 매장 자료를 보고 신메뉴를 추천해요.</p></Card>
              : <Card tone="line" gap="gap-0" pad="px-4"><ul className="divide-y divide-line">{list.data.map((row) => <li key={row.suggestionId}>
                <button type="button" onClick={() => setOpenId(row.suggestionId)} className="flex min-h-14 w-full min-w-0 items-center gap-2 py-2 text-left focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue">
                  {row.addedMenuId ? <Pill tone="ok">추가됨</Pill> : <Pill tone="deep">확인 전</Pill>}
                  <span className="min-w-0 flex-1"><strong className="block truncate text-label text-ink">{row.menuName}</strong><span className="block truncate text-caption text-ink-sub">{row.category ?? '분류 없음'} · {koreaToday(new Date(row.createdAt))}{row.reason ? ' · ' + row.reason : ''}</span></span>
                  <ChevronRight size={16} className="shrink-0 text-ink-sub" aria-hidden="true" />
                </button>
              </li>)}</ul></Card>}
      </section>
      <p className="text-caption text-ink-sub">추천을 받거나 추가해도 기존 메뉴 · 재고 · 발주 · POS는 바뀌지 않아요.</p>

      <div className="border-t border-line pt-6"><MenuImproveSection /></div>

      <Sheet open={Boolean(openId)} onOpenChange={(open) => { if (!open) setOpenId(null) }} title="AI 신메뉴 추천" description="추천 근거와 레시피 초안, 원가를 확인하고 메뉴로 추가할 수 있어요.">
        {openId && <MenuSuggestionDetail key={openId} suggestionId={openId} />}
      </Sheet>
    </Screen>
  )
}
