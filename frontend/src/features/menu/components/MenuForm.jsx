import { useEffect, useId, useRef, useState } from 'react'
import { Sparkles } from 'lucide-react'
import { ButtonLoading } from '@/components/ui/loading'
import { toast } from '@/components/ui/toast'
import { useMenuActions, useMenuCategories, useRecipe, useRecipeDraft } from '@/features/menu/queries'
import {
  RECIPE_DRAFT_STATUS, SIZES, TEMPERATURES, aiFailureMessage, categoryOf, draftFromMenu, emptyMenuDraft, recipeRowsFromResponse, recipeRowsFromSuggestion,
  sameRecipe, toMenuRequest, toRecipeItems, validateMenuDraft, validateRecipeRows,
} from '@/features/menu/menuModel'
import { CategoryCreator, MenuPriceField, MenuSelect, MenuTextField } from './MenuFields'
import RecipeEditor from './RecipeEditor'
import MenuCostSummary from './MenuCostSummary'

/**
 * 메뉴 등록 · 수정 폼 (UF-15 1~4단계). 메뉴 정보를 먼저 저장하고, 레시피가 바뀌었으면 이어서 레시피를 저장한다.
 * 새 메뉴는 첫 저장에서 번호를 받으면 그 번호로 이어서 저장한다 (레시피만 실패해도 다시 누를 때 메뉴가 두 번 생기지 않는다).
 * AI 레시피 초안은 저장된 메뉴에만 요청할 수 있다 (서버가 메뉴 번호로 작업을 시작한다).
 */
export default function MenuForm({ initial, ...props }) {
  const categories = useMenuCategories()
  // 수정이면 서버 레시피를 받은 뒤 폼을 만든다 (편집기의 시작 값). 새 메뉴는 빈 레시피로 시작한다
  const recipe = useRecipe(initial?.id, { enabled: Boolean(initial?.id) })
  const failure = categories.error ?? recipe.error
  // 처음 불러올 때만 화면 전체를 오류 · 로딩으로 바꾼다. 받은 뒤 다시 불러오다 실패하면 폼(입력 · 이미 만든 메뉴 번호)을 유지하고 안에 알린다
  const loaded = Boolean(categories.data) && (!initial?.id || Boolean(recipe.data))
  if (!loaded) {
    if (failure) return <p role="alert" className="text-label text-danger">{failure.message}</p>
    return <p role="status" className="py-6 text-center text-label text-ink-sub">메뉴 정보를 불러오고 있어요…</p>
  }
  return <>
    {failure && <p role="alert" className="mb-3 rounded-input bg-danger-bg p-3 text-caption text-danger">최신 메뉴 정보를 다시 불러오지 못했어요. 입력한 내용은 그대로예요. {failure.message}</p>}
    <MenuFormBody initial={initial} categories={categories.data} initialRows={initial?.id ? recipeRowsFromResponse(recipe.data) : []} {...props} />
  </>
}

function MenuFormBody({ initial, categories: list, initialRows, defaultCategory = '', onSaved, onCancel, onBusyChange, submitLabel, draftJobId }) {
  const [draft, setDraft] = useState(() => initial ? draftFromMenu(initial) : emptyMenuDraft(defaultCategory))
  const [menuId, setMenuId] = useState(initial?.id ?? null)
  const [rows, setRows] = useState(initialRows)
  const [originalRows, setOriginalRows] = useState(initialRows)
  const [recipeConfirmed, setRecipeConfirmed] = useState(false)
  const [suggestionId, setSuggestionId] = useState(null)
  const [error, setError] = useState('')
  const lock = useRef(false)
  const errorRef = useRef(null)
  const formId = useId()
  const action = useMenuActions()
  // 화면을 떠나도 초안이 끝나면 AI 도우미가 알리고, 그 알림(?draftJob=)으로 들어오면 초안을 채운다 (#585)
  const aiDraft = useRecipeDraft(menuId, { notify: true, draftJobId })

  // AI 초안이 오면 편집기에 채운다 (같은 제안은 한 번만). 렌더 중에 한 번 맞추는 방식이라 effect 를 쓰지 않는다
  if (aiDraft.suggestion && aiDraft.suggestion.suggestionId !== suggestionId) {
    setSuggestionId(aiDraft.suggestion.suggestionId)
    setRows(recipeRowsFromSuggestion(aiDraft.suggestion))
    setRecipeConfirmed(false)
  }
  useEffect(() => { if (error) errorRef.current?.focus() }, [error])

  const set = (key, value) => setDraft((current) => ({ ...current, [key]: value }))
  const toggle = (key, value) => set(key, draft[key].includes(value) ? draft[key].filter((entry) => entry !== value) : [...draft[key], value])
  const changeRows = (next) => { setRows(next); setRecipeConfirmed(false) }
  const category = categoryOf(list, draft.category)
  const recipeChanged = !sameRecipe(rows, originalRows)
  const busy = action.isPending

  const save = async (event) => {
    event.preventDefault()
    if (lock.current || aiDraft.running) return
    const validation = validateMenuDraft(draft, list)
      || (recipeChanged && validateRecipeRows(rows))
      || (recipeChanged && rows.length === 0 ? '기본 메뉴 레시피는 재료가 한 줄 이상이어야 해요. 재고를 쓰지 않는 메뉴는 POS 메뉴 연결에서 제외로 두세요.' : '')
      || (recipeChanged && !recipeConfirmed ? '재료와 사용량을 확인한 뒤 레시피 확인에 체크해 주세요.' : '')
    if (validation) { setError(validation); return }
    lock.current = true
    onBusyChange?.(true)
    setError('')
    let savedId = menuId
    try {
      const body = toMenuRequest(draft, list)
      const menu = await action.mutateAsync((api, storeId) => savedId ? api.updateMenu(storeId, savedId, body) : api.createMenu(storeId, body))
      savedId = menu.id
      setMenuId(menu.id)
      if (recipeChanged) {
        try {
          await action.mutateAsync((api, storeId) => api.saveRecipe(storeId, savedId, { items: toRecipeItems(rows), suggestionId }))
          setOriginalRows(rows)
        } catch (err) {
          setError('메뉴 정보는 저장했어요. 레시피는 저장하지 못했어요: ' + err.message)
          return
        }
      }
      toast(initial?.id ? '메뉴 변경 내용을 저장했어요.' : '메뉴를 추가했어요.')
      onSaved?.(menu)
    } catch (err) { setError(err.message) }
    finally { lock.current = false; onBusyChange?.(false) }
  }

  return (
    <form id={formId} onSubmit={save} noValidate className="flex min-w-0 flex-col gap-5 pb-3" aria-busy={busy}>
      {error && <p ref={errorRef} tabIndex={-1} role="alert" className="rounded-input bg-danger-bg p-3 text-label text-danger outline-none focus:ring-2 focus:ring-danger">{error}</p>}
      <div><h3 className="text-body font-bold text-ink">기본 정보</h3><p className="mt-1 text-caption text-ink-sub">* 표시 항목은 필수예요. 저장 전에는 반영되지 않아요.</p></div>
      <MenuTextField label="메뉴명 *" aria-label="메뉴명" aria-required="true" value={draft.name} maxLength={100} onChange={(event) => set('name', event.target.value)} placeholder="예: 아이스 아메리카노" />
      <div className="grid grid-cols-2 gap-3">
        <MenuSelect label="카테고리 *" aria-required="true" value={category?.name ?? draft.category} onChange={(event) => set('category', event.target.value)}>
          <option value="">카테고리 선택</option>
          {list.map((entry) => <option key={entry.name} value={entry.name}>{entry.name}{entry.group ? '' : ' (분류 미등록)'}</option>)}
        </MenuSelect>
        <MenuPriceField label="판매가 *" value={draft.price} onChange={(value) => set('price', value)} aria-label="판매가" aria-required="true" />
      </div>
      <CategoryCreator onAdded={(name) => set('category', name)} />
      {category?.seasonal && <fieldset className="rounded-input bg-woori-tint p-3"><legend className="px-1 text-caption font-bold text-woori-deep">시즌 판매 기간 *</legend><div className="grid grid-cols-2 gap-3">{[['seasonStartMonth', '시작 월'], ['seasonEndMonth', '종료 월']].map(([key, label]) => <MenuSelect key={key} label={label} value={draft[key]} onChange={(event) => set(key, Number(event.target.value))}>{Array.from({ length: 12 }, (_, index) => <option key={index} value={index + 1}>{index + 1}월</option>)}</MenuSelect>)}</div><p className="mt-2 text-caption text-ink-sub">12월~4월처럼 해를 넘기는 기간도 설정할 수 있어요. 기간 밖에는 시즌 외로 표시돼요.</p></fieldset>}
      <div className="flex flex-col gap-1">
        <MenuTextField label="하루 예상 판매량 (선택)" inputMode="numeric" value={draft.expectedDailySales ?? ''} maxLength={6}
          onChange={(event) => { if (/^\d*$/.test(event.target.value)) set('expectedDailySales', event.target.value) }} placeholder="예: 15" />
        <p className="text-caption text-ink-sub">하루에 몇 개 · 몇 잔 팔 것 같은지 넣어 주세요. 판매 기록이 쌓이기 전에 재료 부족 기준을 계산할 때 써요.</p>
      </div>
      <fieldset><legend className="mb-2 text-caption font-medium text-ink-sub">사이즈 (선택 · 복수 선택)</legend><div className="flex flex-wrap gap-3">{SIZES.map((size) => <label key={size.value} className="flex min-h-11 items-center gap-2 rounded-lg bg-surface-muted px-3 py-2 text-label text-ink"><input type="checkbox" checked={draft.sizes.includes(size.value)} onChange={() => toggle('sizes', size.value)} className="accent-woori-deep" />{size.label}</label>)}</div></fieldset>
      <fieldset><legend className="mb-2 text-caption font-medium text-ink-sub">HOT / ICE (선택 · 복수 선택)</legend><div className="flex gap-3">{TEMPERATURES.map((temperature) => <label key={temperature} className="flex min-h-11 items-center gap-2 rounded-lg bg-surface-muted px-3 py-2 text-label text-ink"><input type="checkbox" checked={draft.temperatures.includes(temperature)} onChange={() => toggle('temperatures', temperature)} className="accent-woori-deep" />{temperature}</label>)}</div><p className="mt-2 text-caption text-ink-sub">지원 온도 정보예요. POS 메뉴 연결은 바뀌지 않아요.</p></fieldset>

      <div className="flex flex-col gap-3 border-t border-line pt-4">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <h3 className="text-body font-bold text-ink">레시피</h3>
          <ButtonLoading loading={aiDraft.running} loadingText="AI가 만드는 중..." disabled={!menuId || busy} full={false} variant="secondary" className="min-h-11 text-label" onClick={aiDraft.start}><Sparkles size={15} aria-hidden="true" />AI 레시피 초안 받기</ButtonLoading>
        </div>
        {!menuId && <p className="text-caption text-ink-sub">메뉴를 먼저 저장하면 AI 레시피 초안을 받을 수 있어요.</p>}
        {RECIPE_DRAFT_STATUS[aiDraft.status] && <p role="status" className="text-caption text-woori-blue">{RECIPE_DRAFT_STATUS[aiDraft.status]}</p>}
        {aiDraft.status === 'FAILED' && <p role="alert" className="text-caption text-danger">{aiFailureMessage(aiDraft.job?.errorCode)}</p>}
        {aiDraft.error && <p role="alert" className="text-caption text-danger">{aiDraft.error.message}</p>}
        {suggestionId && <p className="rounded-lg bg-woori-tint p-3 text-caption text-woori-deep">AI 레시피 초안이에요. 재료 · 사용량 · 품목 연결을 확인하고 고친 뒤 저장해 주세요. 저장 전에는 재고 차감에 쓰지 않아요.</p>}
        <RecipeEditor rows={rows} onChange={changeRows} />
        {recipeChanged && rows.length > 0 && <label className="flex min-h-11 items-start gap-2 rounded-input border border-line p-3 text-caption text-ink"><input type="checkbox" checked={recipeConfirmed} onChange={(event) => setRecipeConfirmed(event.target.checked)} className="mt-0.5 accent-woori-deep" /><span>재료 · 사용량 · 단위를 확인했어요. 이 레시피로 저장합니다.</span></label>}
        {menuId && !recipeChanged && <MenuCostSummary menuId={menuId} />}
      </div>
      <p className="text-caption text-ink-sub">판매 상태는 메뉴 목록에서 바꿀 수 있어요. 앱 등록만으로 POS 판매가 시작되지는 않아요.</p>
      <div className="sticky -bottom-3 z-10 -mx-1 grid grid-cols-2 gap-2 border-t border-line bg-white px-1 pt-3 pb-3"><button type="button" disabled={busy} onClick={onCancel} className="h-[52px] rounded-button border border-line text-label font-bold text-ink focus-visible:outline-2 focus-visible:outline-woori-blue">취소</button><ButtonLoading type="submit" loading={busy} loadingText="저장 중..." disabled={aiDraft.running}>{submitLabel ?? (initial?.id ? '변경 내용 저장' : '저장')}</ButtonLoading></div>
    </form>
  )
}
