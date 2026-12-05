import { useState } from 'react'
import { ArrowLeft, Sparkles } from 'lucide-react'
import { Card, H2 } from '@/components/common/ui'
import { useStockSummaries } from '@/features/inventory/queries'
import { useMenuSearchTrends, useRecipeItems, useTrendKeywords } from '../queries'
import { pickedTrendKeyword, shownTrendKeywords } from '../menuModel'
import { MENU_FOCUS_LIMIT, MENU_RECOMMEND_TYPES, RECOMMEND_DIRECTIONS, recommendationFocus, twoWeekTrends } from '../menuRecommendationModel'
import MenuTrendKeywords from './MenuTrendKeywords'

/** 방향 선택 → 재료/검색 후보와 요청 확인 → 생성. 첫 다음에서는 AI를 호출하지 않는다. */
export default function MenuRecommendationFlow({ step, onStep, suggest, onRecommend, actionRef, recommendationOpen }) {
  const [direction, setDirection] = useState(RECOMMEND_DIRECTIONS[0].value)
  const [menuType, setMenuType] = useState('BEVERAGE')
  const [selectedIds, setSelectedIds] = useState([])
  const [prompt, setPrompt] = useState('')
  const [search, setSearch] = useState('')
  const [keyword, setKeyword] = useState(null)
  const choosingStock = step === 'DETAIL' && direction === 'STOCK'
  const itemsQuery = useRecipeItems({ enabled: choosingStock })
  const stocks = useStockSummaries({ enabled: choosingStock })
  const choosingTrend = step === 'DETAIL' && direction === 'TREND'
  const keywordQuery = useTrendKeywords({ enabled: choosingTrend })
  const keywordView = shownTrendKeywords(keywordQuery)
  const picked = pickedTrendKeyword(keywordView, keyword)
  if (keyword !== null && picked === null) setKeyword(null)
  const candidates = keywordView?.keywords.map((entry) => entry.keyword) ?? []
  const trends = useMenuSearchTrends(candidates, { enabled: choosingTrend && candidates.length > 0 })
  const items = (itemsQuery.data ?? []).filter((item) => item.itemType === 'INGREDIENT')
  const selected = items.filter((item) => selectedIds.includes(item.id))
  const stockOf = (id) => stocks.data?.content?.find((row) => row.itemId === id)
  const rising = twoWeekTrends(trends.data, trends.data?.startDate).filter((row) => row.changeRate > 0).sort((a, b) => b.changeRate - a.changeRate)
  const risingNames = rising.map((row) => row.keyword)
  const requestedTrends = picked ? [picked] : []
  const baseFocus = recommendationFocus(direction, selected, '', requestedTrends, menuType)
  const focus = recommendationFocus(direction, selected, prompt, requestedTrends, menuType)
  const promptLimit = Math.max(0, MENU_FOCUS_LIMIT - baseFocus.length - ' 요청: '.length)
  const invalidStock = direction === 'STOCK' && (itemsQuery.isPending || Boolean(itemsQuery.error) || selected.length < 1 || selected.length > 3 || selected.length !== selectedIds.length
    || selected.some((item) => stockOf(item.id)?.estimatedQty != null && Number(stockOf(item.id).estimatedQty) <= 0))
  const blocked = invalidStock || focus.length > MENU_FOCUS_LIMIT || (direction === 'TREND' && (keywordQuery.isPending || (candidates.length > 0 && trends.isPending)))
  const changeStep = (nextStep) => {
    setPrompt('')
    onStep(nextStep)
  }
  const next = () => {
    if (step === 'DIRECTION') { changeStep('DETAIL'); return }
    if (suggest.running || step === 'RESULT') { onRecommend(); return }
    if (step === 'DETAIL' && !blocked) onRecommend(focus)
  }

  return <Card tone="line" gap="gap-4" pad="p-4 sm:p-5">
    <div className="flex items-center justify-between gap-3">
      <div className="flex min-w-0 items-center gap-1">
        {step === 'DETAIL' && <button type="button" aria-label="추천 방향 다시 선택" disabled={suggest.running} onClick={() => changeStep('DIRECTION')} className="-ml-1 grid size-8 shrink-0 place-items-center rounded-lg text-ink-sub hover:bg-surface-muted disabled:opacity-50"><ArrowLeft size={16} aria-hidden="true" /></button>}
        <H2>{step === 'DIRECTION' ? '추천받기' : step === 'RESULT' ? '추천 결과' : direction === 'STOCK' ? '재료와 요청 선택' : '트렌드와 요청 확인'}</H2>
      </div>
      <div className="flex shrink-0 flex-wrap justify-end gap-2">
        {step === 'RESULT' && <button type="button" onClick={() => { suggest.reset(); changeStep('DIRECTION') }} className="min-h-8 text-[11px] font-bold text-ink-sub">다시 선택</button>}
        <button ref={actionRef} type="button" disabled={step === 'DETAIL' && blocked && !suggest.running} onClick={next}
          aria-haspopup={step === 'DIRECTION' ? undefined : 'dialog'} aria-expanded={step === 'DIRECTION' ? undefined : recommendationOpen}
          className={step === 'DIRECTION' ? 'assistant-action inline-flex h-8 shrink-0 items-center justify-center rounded-lg bg-woori-deep px-3 text-[12px] font-bold text-white transition hover:opacity-90 focus-visible:outline-2 focus-visible:outline-woori-blue disabled:opacity-50' : 'assistant-action inline-flex min-h-8 max-w-full shrink-0 cursor-pointer items-center gap-1 rounded-lg bg-white px-2 text-[11px] font-bold whitespace-nowrap text-woori-deep shadow-sm transition hover:bg-woori-deep hover:text-white focus-visible:outline-2 focus-visible:outline-woori-blue active:scale-[0.98] disabled:cursor-not-allowed disabled:opacity-50 sm:px-2.5 sm:text-caption'}>
          {step !== 'DIRECTION' && <Sparkles size={13} aria-hidden="true" />}{step === 'DIRECTION' ? '다음' : step === 'RESULT' ? '추천 결과 보기' : suggest.running ? '추천 진행 보기' : 'AI 메뉴 추천'}
        </button>
      </div>
    </div>

    {step === 'DIRECTION' && <fieldset className="flex min-w-0 flex-col gap-2">
      <legend className="mb-2 text-caption font-medium text-ink-sub">추천 방향을 선택해 주세요</legend>
      {RECOMMEND_DIRECTIONS.map((item) => <label key={item.value} className="block cursor-pointer">
        <input type="radio" name="menu-recommendation-direction" value={item.value} checked={direction === item.value} onChange={() => setDirection(item.value)} disabled={suggest.running} className="peer sr-only" />
        <span className="flex min-h-20 flex-col justify-center gap-1 rounded-input border border-line bg-white p-4 transition-colors peer-checked:border-woori-deep peer-checked:bg-woori-tint peer-checked:ring-1 peer-checked:ring-woori-deep peer-focus-visible:outline-2 peer-focus-visible:outline-offset-2 peer-focus-visible:outline-woori-blue peer-disabled:opacity-60"><strong className="text-label text-ink">{item.label}</strong><span className="text-caption text-ink-sub">{item.description}</span></span>
      </label>)}
    </fieldset>}

    {step === 'DETAIL' && <>
      <fieldset className="flex flex-wrap items-center gap-2 rounded-xl bg-surface-muted px-3 py-2.5">
        <legend className="sr-only">추천할 메뉴 종류</legend>
        <span aria-hidden="true" className="mr-1 text-[12px] font-medium text-ink-sub">메뉴 종류</span>
        {MENU_RECOMMEND_TYPES.map((type) => <label key={type.value} className="cursor-pointer">
          <input type="radio" name="menu-recommendation-type" value={type.value} checked={menuType === type.value} onChange={() => setMenuType(type.value)} disabled={suggest.running} className="peer sr-only" />
          <span className="inline-flex min-h-8 items-center rounded-lg border border-line bg-white px-4 text-[12px] font-bold text-ink-sub transition peer-checked:border-woori-deep peer-checked:bg-woori-tint peer-checked:text-woori-deep peer-focus-visible:outline-2 peer-focus-visible:outline-woori-blue peer-disabled:opacity-50">{type.label}</span>
        </label>)}
      </fieldset>
      {direction === 'STOCK' ? <div className="flex min-w-0 flex-col gap-3">
        <p className="text-caption font-bold text-ink">활용할 재료를 1~3개 선택해 주세요 <span className="num text-woori-deep">{selected.length}/3</span></p>
        {itemsQuery.isPending ? <p role="status" className="text-caption text-ink-sub">매장 재료를 불러오고 있어요…</p>
          : itemsQuery.error ? <p role="alert" className="text-caption text-danger">{itemsQuery.error.message}<button type="button" onClick={() => itemsQuery.refetch()} className="ml-2 min-h-11 font-bold underline">다시 조회</button></p>
            : <>
              <input aria-label="활용할 재료 검색" value={search} onChange={(event) => setSearch(event.target.value)} placeholder="재료 검색" className="h-11 rounded-input border border-line bg-white px-3 text-label outline-none focus:ring-2 focus:ring-woori-blue" />
              <div role="group" aria-label="활용할 재료" className="flex flex-wrap gap-2">
                {items.filter((item) => item.name.includes(search.trim())).map((item) => {
                  const checked = selectedIds.includes(item.id)
                  const stock = stockOf(item.id)
                  const empty = stock?.estimatedQty != null && Number(stock.estimatedQty) <= 0
                  return <label key={item.id} title={empty ? '재고 확인이 필요한 재료예요.' : undefined} className="max-w-full cursor-pointer">
                    <input type="checkbox" checked={checked} disabled={suggest.running || (!checked && (selectedIds.length >= 3 || empty))} onChange={() => setSelectedIds(checked ? selectedIds.filter((id) => id !== item.id) : [...selectedIds, item.id])} className="peer sr-only" />
                    <span className="inline-flex min-h-9 max-w-full items-center rounded-lg border border-line bg-white px-3 py-1.5 text-[12px] font-medium break-words text-ink-sub transition peer-checked:border-woori-deep peer-checked:bg-woori-tint peer-checked:font-bold peer-checked:text-woori-deep peer-focus-visible:outline-2 peer-focus-visible:outline-woori-blue peer-disabled:opacity-40">{item.name}{empty && <span className="sr-only"> (재고 확인 필요)</span>}</span>
                  </label>
                })}
              </div>
              {items.filter((item) => item.name.includes(search.trim())).length === 0 && <p className="text-caption text-ink-sub">선택할 재료가 없어요.</p>}
              {stocks.error && <p role="alert" className="text-[11px] text-warning">{stocks.error.message} 등록된 재료는 선택할 수 있어요.<button type="button" onClick={() => stocks.refetch()} className="ml-1 min-h-11 font-bold underline">수량 다시 조회</button></p>}
            </>}
      </div> : <div className="flex flex-col gap-3 rounded-input bg-woori-tint p-3">
        <h3 className="text-label font-bold text-ink">요즘 카페 트렌드</h3>
        {keywordQuery.isPending ? <p role="status" className="text-caption text-ink-sub">트렌드 키워드를 확인하고 있어요…</p>
          : keywordQuery.error ? <p role="alert" className="text-caption text-danger">{keywordQuery.error.message}<button type="button" onClick={() => keywordQuery.refetch()} className="ml-2 min-h-11 font-bold underline">다시 조회</button></p>
            : keywordView ? <MenuTrendKeywords view={keywordView} picked={picked} onPick={setKeyword} disabled={suggest.running} />
              : <p className="text-caption text-ink-sub">아직 받은 트렌드 키워드가 없어요. 원하는 방향을 적어 추천받을 수 있어요.</p>}
        {candidates.length > 0 && (trends.isPending ? <p role="status" className="text-caption text-ink-sub">최근 2주 검색 관심도를 확인하고 있어요…</p>
          : trends.error ? <p role="alert" className="text-caption text-danger">{trends.error.message}<button type="button" onClick={() => trends.refetch()} className="ml-2 min-h-11 font-bold underline">다시 조회</button></p>
            : trends.data?.mock ? <p className="text-caption text-warning">검색 예시 데이터여서 실제 상승률은 표시하지 않아요.</p>
              : rising.length ? <><p className="text-caption text-ink">{risingNames.join(', ')}의 검색 관심도가 오르고 있어요.</p><div className="flex flex-wrap gap-2">{rising.map((row) => <span key={row.keyword} className="rounded-lg bg-white px-2 py-1 text-caption font-bold text-woori-deep">{row.keyword} +{row.changeRate.toFixed(1)}%</span>)}</div></>
                : <p className="text-caption text-ink-sub">조회한 키워드에서 상승을 확인할 수 있는 자료가 없어요.</p>)}
        {candidates.length > 0 && <p className="text-[10px] leading-relaxed text-ink-sub">최근 7일과 이전 7일의 상대 관심도를 비교해요. 검색 횟수나 전체 인기 순위는 아니에요.</p>}
      </div>}
      <div className="flex min-w-0 flex-col gap-1">
        <label className="flex min-w-0 flex-col gap-1.5 text-caption font-medium text-ink-sub">하고 싶은 말 (선택)
          <textarea rows={3} value={prompt} maxLength={promptLimit} aria-describedby="menu-request-help menu-request-count" disabled={suggest.running} onChange={(event) => setPrompt(event.target.value)} placeholder={direction === 'STOCK' ? `예: 고른 재료로 ${menuType === 'FOOD' ? '간단한 푸드' : '달지 않은 음료'}를 만들고 싶어요.` : '예: 우유 없이 만들 수 있는 메뉴로 추천해 주세요.'} className="w-full resize-y rounded-input border border-line bg-surface-muted p-3 text-[13px] text-ink outline-none focus:ring-2 focus:ring-woori-blue disabled:opacity-60" />
        </label>
        <div className="flex items-start justify-between gap-2 text-[11px] text-ink-sub">
          <p id="menu-request-help" className="min-w-0 leading-relaxed">재료·요청을 합쳐 100자까지 전달해요. 이름·전화번호는 적지 말아 주세요.</p>
          <span id="menu-request-count" className="num shrink-0">{prompt.length}/{promptLimit}</span>
        </div>
        {focus.length > MENU_FOCUS_LIMIT && <p role="alert" className="text-caption text-danger">선택 재료나 요청을 줄여 100자 이내로 맞춰 주세요.</p>}
      </div>
    </>}
    {step === 'RESULT' && <p role="status" className="text-caption text-ink-sub">추천이 도착했어요. 결과 보기에서 확인해 주세요.</p>}
  </Card>
}
