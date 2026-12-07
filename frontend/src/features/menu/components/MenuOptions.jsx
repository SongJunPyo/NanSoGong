import { useRef, useState } from 'react'
import { Pencil, Plus, Sparkles } from 'lucide-react'
import { Card, H2, Pill } from '@/components/common/ui'
import { Sheet } from '@/components/ui/sheet'
import { ButtonLoading } from '@/components/ui/loading'
import { toast } from '@/components/ui/toast'
import { useMenuActions, useRecipe, useRecipeDraft, useRecipes } from '@/features/menu/queries'
import {
  RECIPE_DRAFT_STATUS, aiFailureMessage, previewOptions, recipeRowsFromResponse, recipeRowsFromSuggestion, sameRecipe, toRecipeItems,
  unitLabel, validateRecipeRows,
} from '@/features/menu/menuModel'
import { won } from '@/lib/format'
import { MenuPriceField, MenuSelect, MenuTextField } from './MenuFields'
import RecipeEditor from './RecipeEditor'

const OPTION_STATE = { ON_SALE: { label: '사용 중', tone: 'ok' }, SOLD_OUT: { label: '품절', tone: 'amber' }, INACTIVE: { label: '사용 중지', tone: 'gray' } }

/**
 * 옵션 추가 · 수정 폼. 옵션 정보를 저장한 뒤 레시피(기본 대비 증감량)가 바뀌었으면 이어서 저장한다.
 * AI 레시피 초안(#220)은 저장된 옵션에만 요청할 수 있다. 초안을 보고 저장하면 레시피에 그 제안 번호를 남긴다
 */
function OptionForm({ menu, option, initialRows, onDone }) {
  const [name, setName] = useState(option?.name ?? '')
  const [price, setPrice] = useState(option ? Number(option.price) : 0)
  const [rows, setRows] = useState(initialRows)
  const [optionId, setOptionId] = useState(option?.id ?? null)
  const [suggestionId, setSuggestionId] = useState(null)
  const [error, setError] = useState('')
  const lock = useRef(false)
  const action = useMenuActions()
  const aiDraft = useRecipeDraft(optionId)
  // AI 초안이 오면 편집기에 채운다 (같은 제안은 한 번만, MenuForm 과 같은 방식)
  if (aiDraft.suggestion && aiDraft.suggestion.suggestionId !== suggestionId) {
    setSuggestionId(aiDraft.suggestion.suggestionId)
    setRows(recipeRowsFromSuggestion(aiDraft.suggestion, { delta: true }))
  }
  const save = async (event) => {
    event.preventDefault()
    if (lock.current || aiDraft.running) return
    const changed = !sameRecipe(rows, initialRows)
    const message = !name.trim() ? '옵션명을 입력해 주세요.' : price === '' || !Number.isSafeInteger(Number(price)) || Number(price) < 0 ? '추가 금액은 0 이상의 정수로 입력해 주세요.' : changed ? validateRecipeRows(rows, { delta: true }) : ''
    if (message) { setError(message); return }
    lock.current = true; setError('')
    let savedId = optionId
    try {
      const body = { name: name.trim(), price: Number(price) }
      const saved = await action.mutateAsync((api, storeId) => savedId ? api.updateOption(storeId, menu.id, savedId, body) : api.createOption(storeId, menu.id, body))
      savedId = saved.id
      setOptionId(saved.id)
      if (changed) {
        try { await action.mutateAsync((api, storeId) => api.saveRecipe(storeId, savedId, { items: toRecipeItems(rows), suggestionId })) }
        catch (err) { setError('옵션은 저장했어요. 레시피는 저장하지 못했어요: ' + err.message); return }
      }
      toast('옵션을 저장했어요.')
      onDone()
    } catch (err) { setError(err.message) }
    finally { lock.current = false }
  }
  return (
    <form onSubmit={save} noValidate className="flex flex-col gap-4 pb-3">
      <p className="text-caption text-ink-sub">기본 메뉴: <strong className="text-ink">{menu.name}</strong></p>
      <div className="grid grid-cols-2 gap-3"><MenuTextField label="옵션명" value={name} maxLength={100} onChange={(event) => setName(event.target.value)} placeholder="예: 샷 추가" /><MenuPriceField label="추가 금액" value={price} onChange={setPrice} /></div>
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h3 className="text-label font-bold text-ink">레시피 변경 (기본 레시피 대비)</h3>
        <ButtonLoading loading={aiDraft.running} loadingText="AI가 만드는 중..." disabled={!optionId || action.isPending} full={false} variant="secondary" className="min-h-11 text-label" onClick={aiDraft.start}><Sparkles size={15} aria-hidden="true" />AI 초안 받기</ButtonLoading>
      </div>
      {!optionId && <p className="text-caption text-ink-sub">옵션을 먼저 저장하면 AI 레시피 초안을 받을 수 있어요.</p>}
      {RECIPE_DRAFT_STATUS[aiDraft.status] && <p role="status" className="text-caption text-woori-blue">{RECIPE_DRAFT_STATUS[aiDraft.status]}</p>}
      {aiDraft.status === 'FAILED' && <p role="alert" className="text-caption text-danger">{aiFailureMessage(aiDraft.job?.errorCode)}</p>}
      {aiDraft.error && <p role="alert" className="text-caption text-danger">{aiDraft.error.message}</p>}
      {suggestionId && <p className="rounded-lg bg-woori-tint p-3 text-caption text-woori-deep">AI 초안이에요. 빼는 재료는 음수, 더하는 재료는 양수예요. 확인하고 고친 뒤 저장해 주세요. 저장 전에는 재고 차감에 쓰지 않아요.</p>}
      <RecipeEditor delta rows={rows} onChange={setRows} />
      <p className="text-caption text-ink-sub">재료를 모두 지우고 저장하면 이 옵션은 재료를 바꾸지 않아요.</p>
      {error && <p role="alert" className="text-caption text-danger">{error}</p>}
      <div className="grid grid-cols-2 gap-2"><button type="button" disabled={action.isPending} onClick={onDone} className="rounded-input border border-line text-label font-bold text-ink">취소</button><ButtonLoading type="submit" loading={action.isPending} loadingText="저장 중..." disabled={aiDraft.running}>옵션 저장</ButtonLoading></div>
    </form>
  )
}

/** 옵션 관리: 기본 메뉴마다 옵션 · 옵션 레시피를 관리한다. 옵션은 지우지 않고 사용 중지한다 */
export default function MenuOptions({ menus }) {
  const [menuId, setMenuId] = useState(menus[0]?.id ?? null)
  const [selected, setSelected] = useState([])
  const [editing, setEditing] = useState(null)        // { option } 수정 · { option: null } 추가
  const [error, setError] = useState('')
  const action = useMenuActions()
  const menu = menus.find((entry) => entry.id === menuId) ?? menus[0]
  const options = menu?.options ?? []
  const base = useRecipe(menu?.id)
  const optionRecipes = useRecipes(options.map((option) => option.id))
  const rowsOf = (index) => optionRecipes[index]?.data ? recipeRowsFromResponse(optionRecipes[index].data) : null
  const loadingRecipes = base.isPending || optionRecipes.some((entry) => entry.isPending)
  const chosen = options.map((option, index) => ({ ...option, rows: rowsOf(index) ?? [] })).filter((option) => selected.includes(option.id))
  const preview = menu && base.data ? previewOptions(menu, recipeRowsFromResponse(base.data), chosen) : null
  const toggleUse = async (option) => {
    setError('')
    try {
      await action.mutateAsync((api, storeId) => api.changeSaleStatus(storeId, option.id, option.saleStatus === 'INACTIVE' ? 'ON_SALE' : 'INACTIVE'))
      toast(option.saleStatus === 'INACTIVE' ? '옵션을 다시 사용해요.' : '옵션 사용을 중지했어요.')
    } catch (err) { setError(err.message) }
  }
  if (!menu) return <Card tone="line"><p className="text-label text-ink-sub">옵션을 붙일 메뉴가 없어요. 메뉴를 먼저 추가해 주세요.</p></Card>
  const editingIndex = editing?.option ? options.findIndex((option) => option.id === editing.option.id) : -1

  return (
    <div className="flex flex-col gap-5">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div className="min-w-0 flex-1"><H2>옵션 관리</H2><p className="mt-1 text-caption text-ink-sub">옵션은 메뉴마다 따로 있어요. 추가 금액과 레시피 증감량을 함께 관리해요.</p></div>
        <button type="button" disabled={loadingRecipes} onClick={() => { setEditing({ option: null }); setError('') }} className="inline-flex min-h-11 items-center gap-1 rounded-input bg-woori-deep px-4 text-label font-bold text-white disabled:opacity-50"><Plus size={16} aria-hidden="true" />옵션 추가</button>
      </div>
      <div className="max-w-sm"><MenuSelect label="기본 메뉴" value={menu.id} onChange={(event) => { setMenuId(Number(event.target.value)); setSelected([]) }}>{menus.map((entry) => <option key={entry.id} value={entry.id}>{entry.name}</option>)}</MenuSelect></div>
      {error && <p role="alert" className="text-caption text-danger">{error}</p>}
      <button type="button" aria-pressed={selected.length === 0} onClick={() => setSelected([])} className={`min-h-8 self-start rounded-chip px-3 text-caption ${selected.length === 0 ? 'bg-woori-deep text-white' : 'bg-surface-muted text-ink'}`}>선택 안 함</button>
      {options.length === 0 ? <Card tone="line"><p className="text-label text-ink-sub">이 메뉴에는 옵션이 없어요.</p></Card> : <div className="grid gap-3 md:grid-cols-2">
        {options.map((option, index) => {
          const rows = rowsOf(index)
          const state = OPTION_STATE[option.saleStatus] ?? OPTION_STATE.ON_SALE
          return <Card key={option.id} tone="line" gap="gap-3" pad="p-4">
            <div className="flex items-start justify-between gap-2"><div><h3 className="text-body font-bold text-ink">{option.name}</h3><div className="mt-1 flex flex-wrap gap-1.5"><Pill tone={state.tone}>{state.label}</Pill><Pill tone="gray">{option.posConnected ? 'POS 연결됨' : 'POS 미연결'}</Pill></div></div><p className="num text-body font-bold text-woori-blue">{won(Number(option.price), true)}원</p></div>
            <div className="rounded-input bg-surface-muted p-3 text-caption text-ink">{optionRecipes[index]?.error ? <span className="text-danger">{optionRecipes[index].error.message}</span> : rows === null ? '레시피를 불러오고 있어요…' : rows.length ? rows.map((row) => <p key={row.itemId}>{row.name} {won(row.quantity, true)}{unitLabel(row.unit)}</p>) : '재료 변화 없음'}</div>
            <div className="flex justify-end gap-2"><button type="button" disabled={rows === null} aria-label={option.name + ' 옵션 수정'} onClick={() => { setEditing({ option }); setError('') }} className="inline-flex min-h-11 items-center gap-1 rounded-lg border border-line px-3 py-2 text-caption text-ink disabled:opacity-50"><Pencil size={13} aria-hidden="true" />수정</button><button type="button" disabled={action.isPending} onClick={() => toggleUse(option)} className="inline-flex min-h-11 items-center rounded-lg border border-line px-3 py-2 text-caption text-ink">{option.saleStatus === 'INACTIVE' ? '다시 사용' : '사용 중지'}</button></div>
          </Card>
        })}
      </div>}
      <Card tone="line" gap="gap-4" pad="p-4 sm:p-5">
        <H2>옵션 적용 미리보기</H2>
        <div className="flex flex-wrap gap-3">{options.filter((option) => option.saleStatus !== 'INACTIVE').map((option) => <label key={option.id} className="flex min-h-11 items-center gap-2 text-label text-ink"><input type="checkbox" checked={selected.includes(option.id)} onChange={() => setSelected((current) => current.includes(option.id) ? current.filter((id) => id !== option.id) : [...current, option.id])} className="accent-woori-deep" />{option.name} (+{won(Number(option.price))}원)</label>)}{!options.some((option) => option.saleStatus !== 'INACTIVE') && <p className="text-caption text-ink-sub">사용 중인 옵션이 없어요.</p>}</div>
        {base.error ? <p role="alert" className="text-caption text-danger">{base.error.message}</p> : !preview ? <p className="text-caption text-ink-sub">레시피를 불러오고 있어요…</p> : <>
          <div className="flex items-center justify-between rounded-input bg-woori-tint p-4"><span className="text-label text-ink-sub">기본 메뉴 + 선택 옵션</span><strong className="num text-xl text-woori-deep">{won(preview.price)}원</strong></div>
          {preview.error ? <p role="alert" className="text-caption text-danger">{preview.error}</p> : <div className="flex flex-wrap gap-2">{preview.rows.map((row) => <span key={row.itemId} className="rounded-lg bg-surface-muted px-3 py-2 text-caption text-ink">{row.name} {won(row.quantity)}{unitLabel(row.unit)}</span>)}{!preview.rows.length && <p className="text-caption text-ink-sub">기본 메뉴에 레시피가 없어요.</p>}</div>}
          <p className="text-caption text-ink-sub">모든 주문에 쓰는 재료만 더해 보여 줘요. 포장 · 매장 전용 재료는 빠져요.</p>
        </>}
      </Card>
      <Sheet open={Boolean(editing)} onOpenChange={(open) => { if (!open && !action.isPending) setEditing(null) }} title={editing?.option ? '옵션 수정' : '옵션 추가'} description="옵션 금액과 기본 레시피 대비 재료 증감량을 입력해 주세요.">
        {editing && <OptionForm key={editing.option?.id ?? 'new'} menu={menu} option={editing.option} initialRows={editingIndex >= 0 ? rowsOf(editingIndex) ?? [] : []} onDone={() => setEditing(null)} />}
      </Sheet>
    </div>
  )
}
