import { useState } from 'react'
import { ArrowLeft } from 'lucide-react'
import { Card, H2 } from '@/components/common/ui'
import { ButtonLoading } from '@/components/ui/loading'
import { useStockSummaries } from '@/features/inventory/queries'
import { useMenuSearchTrends, useRecipeItems, useTrendKeywords } from '../queries'
import { pickedTrendKeyword, shownTrendKeywords, unitLabel } from '../menuModel'
import { MENU_FOCUS_LIMIT, RECOMMEND_DIRECTIONS, recommendationFocus, twoWeekTrends } from '../menuRecommendationModel'
import MenuRecommendationCard from './MenuRecommendationCard'
import MenuTrendKeywords from './MenuTrendKeywords'

/** 방향 선택 → 재료/검색 후보와 요청 확인 → 생성. 첫 다음에서는 AI를 호출하지 않는다. */
export default function MenuRecommendationFlow({ step, onStep, suggest, onOpen, children }) {
  const [direction, setDirection] = useState(RECOMMEND_DIRECTIONS[0].value)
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
  const baseFocus = recommendationFocus(direction, selected, '', requestedTrends)
  const focus = recommendationFocus(direction, selected, prompt, requestedTrends)
  const promptLimit = Math.max(0, MENU_FOCUS_LIMIT - baseFocus.length - ' 요청: '.length)
  const invalidStock = direction === 'STOCK' && (itemsQuery.isPending || Boolean(itemsQuery.error) || selected.length < 1 || selected.length > 3 || selected.length !== selectedIds.length
    || selected.some((item) => stockOf(item.id)?.estimatedQty != null && Number(stockOf(item.id).estimatedQty) <= 0))
  const blocked = invalidStock || focus.length > MENU_FOCUS_LIMIT || (direction === 'TREND' && (keywordQuery.isPending || (candidates.length > 0 && trends.isPending)))
  const next = () => {
    if (step === 'DIRECTION') { onStep('DETAIL'); return }
    if (step === 'DETAIL' && !blocked && !suggest.running) suggest.start(focus)
  }

  return <Card tone="line" gap="gap-4" pad="p-4 sm:p-5">
    <div className="flex items-center justify-between gap-3">
      <div className="flex min-w-0 items-center gap-1">
        {step === 'DETAIL' && <button type="button" aria-label="추천 방향 다시 선택" disabled={suggest.running} onClick={() => onStep('DIRECTION')} className="-ml-2 grid size-11 shrink-0 place-items-center rounded-lg text-ink-sub hover:bg-surface-muted disabled:opacity-50"><ArrowLeft size={18} aria-hidden="true" /></button>}
        <H2>{step === 'DIRECTION' ? '추천받기' : step === 'RESULT' ? '추천 결과' : direction === 'STOCK' ? '재료와 요청 선택' : '트렌드와 요청 확인'}</H2>
      </div>
      {step === 'RESULT' ? <button type="button" onClick={() => { suggest.reset(); onStep('DIRECTION') }} className="min-h-11 shrink-0 text-caption font-bold text-woori-deep">다시 선택</button>
        : <ButtonLoading full={false} className="assistant-action min-w-20 shrink-0" disabled={step === 'DETAIL' && blocked} loading={suggest.running} loadingText="추천 중..." onClick={next}>다음</ButtonLoading>}
    </div>

    {step === 'DIRECTION' && <fieldset className="flex min-w-0 flex-col gap-2">
      <legend className="mb-2 text-caption font-medium text-ink-sub">추천 방향을 선택해 주세요</legend>
      {RECOMMEND_DIRECTIONS.map((item) => <label key={item.value} className="block cursor-pointer">
        <input type="radio" name="menu-recommendation-direction" value={item.value} checked={direction === item.value} onChange={() => setDirection(item.value)} disabled={suggest.running} className="peer sr-only" />
        <span className="flex min-h-20 flex-col justify-center gap-1 rounded-input border border-line bg-white p-4 transition-colors peer-checked:border-woori-deep peer-checked:bg-woori-tint peer-checked:ring-1 peer-checked:ring-woori-deep peer-focus-visible:outline-2 peer-focus-visible:outline-offset-2 peer-focus-visible:outline-woori-blue peer-disabled:opacity-60"><strong className="text-label text-ink">{item.label}</strong><span className="text-caption text-ink-sub">{item.description}</span></span>
      </label>)}
    </fieldset>}

    {step === 'DETAIL' && <>
      {direction === 'STOCK' ? <div className="flex min-w-0 flex-col gap-3">
        <p className="text-caption font-bold text-ink">활용할 재료를 1~3개 선택해 주세요 <span className="num text-woori-deep">{selected.length}/3</span></p>
        {itemsQuery.isPending ? <p role="status" className="text-caption text-ink-sub">매장 재료를 불러오고 있어요…</p>
          : itemsQuery.error ? <p role="alert" className="text-caption text-danger">{itemsQuery.error.message}<button type="button" onClick={() => itemsQuery.refetch()} className="ml-2 min-h-11 font-bold underline">다시 조회</button></p>
            : <>
              <input aria-label="활용할 재료 검색" value={search} onChange={(event) => setSearch(event.target.value)} placeholder="재료 검색" className="h-11 rounded-input border border-line bg-white px-3 text-label outline-none focus:ring-2 focus:ring-woori-blue" />
              <div className="grid max-h-60 gap-2 overflow-y-auto sm:grid-cols-2">
                {items.filter((item) => item.name.includes(search.trim())).map((item) => {
                  const checked = selectedIds.includes(item.id)
                  const stock = stockOf(item.id)
                  const empty = stock?.estimatedQty != null && Number(stock.estimatedQty) <= 0
                  return <label key={item.id} className={`flex min-h-16 min-w-0 items-center gap-2 rounded-input border p-3 ${checked ? 'border-woori-deep bg-woori-tint' : 'border-line bg-white'}`}>
                    <input type="checkbox" checked={checked} disabled={suggest.running || (!checked && (selectedIds.length >= 3 || empty))} onChange={() => setSelectedIds(checked ? selectedIds.filter((id) => id !== item.id) : [...selectedIds, item.id])} className="size-4 shrink-0 accent-woori-deep" />
                    <span className="min-w-0"><strong className="block break-words text-caption text-ink">{item.name}</strong><span className="block text-[11px] text-ink-sub">{stocks.error || !stock || stock.estimatedQty == null ? '수량 확인 필요' : empty ? '재고 확인 필요' : `추정 ${Number(stock.estimatedQty).toLocaleString('ko-KR')} ${unitLabel(item.unit)}`}</span></span>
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
      <label className="flex min-w-0 flex-col gap-1.5 text-caption font-medium text-ink-sub">하고 싶은 말 (선택)
        <textarea rows={3} value={prompt} maxLength={promptLimit} disabled={suggest.running} onChange={(event) => setPrompt(event.target.value)} placeholder={direction === 'STOCK' ? '예: 고른 재료로 달지 않은 음료를 만들고 싶어요.' : '예: 우유 없이 만들 수 있는 메뉴로 추천해 주세요.'} className="w-full resize-y rounded-input border border-line bg-surface-muted p-3 text-label text-ink outline-none focus:ring-2 focus:ring-woori-blue disabled:opacity-60" />
        <span className="num text-right text-[11px]">{prompt.length}/{promptLimit}</span>
      </label>
      <p className="text-[11px] text-ink-sub">재료·요청을 합쳐 100자까지 전달해요. 이름·전화번호는 적지 말아 주세요.</p>
      {focus.length > MENU_FOCUS_LIMIT && <p role="alert" className="text-caption text-danger">선택 재료나 요청을 줄여 100자 이내로 맞춰 주세요.</p>}
    </>}
    {step === 'RESULT' && suggest.suggestionId && <MenuRecommendationCard suggestionId={suggest.suggestionId} onOpen={onOpen} />}
    {children}
  </Card>
}
