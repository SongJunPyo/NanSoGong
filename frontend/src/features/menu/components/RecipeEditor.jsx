import { useState } from 'react'
import { PackagePlus, Plus, Trash2 } from 'lucide-react'
import { Sheet } from '@/components/ui/sheet'
import { ItemCreateForm } from '@/features/inventory/pages/ItemEditPage'
import { useAddRecipeItem, useRecipeItems } from '@/features/menu/queries'
import { APPLIES_TO, DRAFT_LINE_NOTE, draftUnitNote, itemUnitFromRow, linkedUnitNote, unitLabel } from '@/features/menu/menuModel'

// 등록 버튼을 보일 줄: 매장에 없는 새 재료 · 매장 품목에서 못 찾은 재료. 이름이 겹치거나 사용 중지된 품목 줄은 이미 품목이 있어 보이지 않는다
const CREATABLE_NOTES = [DRAFT_LINE_NOTE.NEW_ITEM, DRAFT_LINE_NOTE.ITEM_NOT_FOUND]

/**
 * 레시피 편집기. 재료는 매장의 사용 중 재고 품목에서만 고른다 (레시피 저장은 등록 품목만 받는다). 단위는 품목의 관리 단위를 따른다.
 * delta: 옵션 레시피 (기본 레시피 대비 증감량, 음수 가능). 레시피를 편집해도 재고 데이터는 바꾸지 않는다.
 * 목록에 없는 재료는 이 화면을 떠나지 않고 팝업에서 재고 품목으로 등록한다 (품목 등록 화면과 같은 폼).
 *   AI 초안의 새 재료 줄은 그 이름 · 단위로 시작하고, 저장하면 그 줄에 연결한다. 아래쪽 버튼으로 등록하면 새 줄로 넣는다
 */
export default function RecipeEditor({ rows, onChange, delta = false }) {
  const items = useRecipeItems()
  const addRecipeItem = useAddRecipeItem()
  const [creating, setCreating] = useState(null) // { index: 줄 번호 | null(새 줄), name, unit }
  // 저장 중에는 팝업을 닫지 않는다: 닫히면 저장 결과를 받을 폼이 사라져, 품목은 생기는데 줄에 연결되지 않는다
  const [saving, setSaving] = useState(false)
  const list = items.data ?? []
  const update = (index, changes) => onChange(rows.map((row, position) => position === index ? { ...row, ...changes } : row))
  const open = (target) => { setSaving(false); setCreating(target) }
  const created = (item) => {
    addRecipeItem(item)
    const picked = { itemId: item.id, name: item.name, unit: item.unit }
    // 팝업이 열린 사이 AI 초안이 와서 줄이 바뀌었을 수 있다: 그 줄이 아직 같은 이름의 빈 줄일 때만 연결하고, 아니면 새 줄로 넣는다
    const target = creating?.index != null ? rows[creating.index] : null
    if (target && target.itemId == null && target.name === creating.name) update(creating.index, { ...picked, note: linkedUnitNote(target, item) })
    else onChange([...rows, { ...picked, quantity: '', appliesTo: 'ALL' }])
    setSaving(false)
    setCreating(null)
  }
  const inputClass = 'mt-1 h-11 w-full min-w-0 rounded-lg border border-line bg-white px-3 text-label text-ink outline-none focus:ring-2 focus:ring-woori-blue'
  return (
    <div className="flex flex-col gap-3">
      {items.error && <p role="alert" className="text-caption text-danger">재고 품목을 불러오지 못했어요. {items.error.message}</p>}
      {rows.length === 0 && <p className="rounded-input bg-surface-muted p-4 text-caption text-ink-sub">아직 재료가 없어요. 재료를 추가해 주세요.</p>}
      {rows.map((row, index) => {
        // 품목 목록을 다 받은 뒤에만 '사용 중지' 로 판단한다 (불러오는 중 · 실패에는 이름만 보여 준다)
        const known = list.some((item) => item.id === row.itemId)
        const inactive = items.isSuccess && !known
        const unlinked = row.itemId == null && Boolean(row.name) && CREATABLE_NOTES.includes(row.note)
        return (
          <fieldset key={index} className="min-w-0 rounded-input bg-surface-muted p-3">
            <legend className="sr-only">재료 {index + 1}</legend>
            <div className="grid grid-cols-[minmax(0,1fr)_2.75rem] items-end gap-2">
              <label className="min-w-0 text-caption text-ink-sub">재고 품목
                <select aria-label={'재료 ' + (index + 1) + ' 재고 품목'} value={row.itemId ?? ''} onChange={(event) => {
                  const item = list.find((entry) => String(entry.id) === event.target.value)
                  update(index, item ? { itemId: item.id, name: item.name, unit: item.unit, note: draftUnitNote(row, item) } : { itemId: null })
                }} className={inputClass}>
                  <option value="">{row.itemId == null && row.name ? `'${row.name}'` : '품목 선택'}</option>
                  {!known && row.itemId != null && <option value={row.itemId}>{row.name}{inactive ? ' (사용 중지된 품목)' : ''}</option>}
                  {list.map((item) => <option key={item.id} value={item.id}>{item.name} ({unitLabel(item.unit)})</option>)}
                </select>
              </label>
              <button type="button" aria-label={'재료 ' + (index + 1) + ' 삭제'} onClick={() => onChange(rows.filter((_, position) => position !== index))} className="flex size-11 items-center justify-center rounded-lg text-ink-sub hover:bg-danger-bg hover:text-danger focus-visible:outline-2 focus-visible:outline-woori-blue"><Trash2 size={17} aria-hidden="true" /></button>
            </div>
            <div className="mt-2 grid grid-cols-2 gap-2">
              <label className="min-w-0 text-caption text-ink-sub">{delta ? '증감량' : '사용량'}{row.unit ? ` (${unitLabel(row.unit)})` : ''}
                <input aria-label={'재료 ' + (index + 1) + ' 수량'} type="number" step="0.001" min={delta ? undefined : '0.001'} value={row.quantity} onChange={(event) => update(index, { quantity: event.target.value, ...(row.draftUnit && row.itemId != null ? { note: '' } : {}) })} className={inputClass} />
              </label>
              <label className="min-w-0 text-caption text-ink-sub">쓰는 주문
                <select aria-label={'재료 ' + (index + 1) + ' 주문 유형'} value={row.appliesTo ?? 'ALL'} onChange={(event) => update(index, { appliesTo: event.target.value })} className={inputClass}>
                  {APPLIES_TO.map((entry) => <option key={entry.value} value={entry.value}>{entry.label}</option>)}
                </select>
              </label>
            </div>
            {/* 품목이 비어 있는 AI 초안 줄: 새 재료 안내 문구 대신 등록 버튼을 둔다. 다른 이유(이름 겹침 등)는 문구도 남긴다 */}
            {row.note && !(unlinked && row.note === DRAFT_LINE_NOTE.NEW_ITEM) && <p className="mt-2 text-caption text-warning">{row.note}</p>}
            {unlinked && <button type="button" aria-label={`'${row.name}' 재고 품목으로 등록`} onClick={() => open({ index, name: row.name, unit: itemUnitFromRow(row.unit) })} className="mt-2 inline-flex min-h-11 w-full items-center justify-center gap-1.5 rounded-lg border border-woori-blue/40 bg-white px-3 text-label font-bold text-woori-deep hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-woori-blue"><PackagePlus size={16} aria-hidden="true" />재고 품목으로 등록</button>}
          </fieldset>
        )
      })}
      <button type="button" onClick={() => onChange([...rows, { itemId: null, name: '', unit: null, quantity: '', appliesTo: 'ALL' }])} className="inline-flex min-h-11 items-center justify-center gap-1 rounded-input border border-dashed border-woori-blue/40 px-3 text-label font-bold text-woori-blue focus-visible:outline-2 focus-visible:outline-woori-blue"><Plus size={16} aria-hidden="true" />재료 추가</button>
      <p className="text-caption text-ink-sub">{delta ? '기본 레시피에서 뺄 재료는 음수, 더할 재료는 양수로 입력해 주세요. ' : ''}목록에 없는 재료는 <button type="button" onClick={() => open({ index: null, name: '', unit: null })} className="font-bold text-woori-deep underline focus-visible:outline-2 focus-visible:outline-woori-blue">재고 품목으로 등록</button>해 주세요. 메뉴를 등록해도 재고 수량은 생기지 않아요.</p>
      <Sheet open={Boolean(creating)} onOpenChange={(next) => { if (!next && !saving) setCreating(null) }} title="재고 품목 등록" description="저장하면 이 레시피에 바로 연결돼요. 초기 재고는 재고 화면에서 입력해 주세요.">
        {creating && <ItemCreateForm key={`${creating.index}:${creating.name}`} name={creating.name} unit={creating.unit} onSaved={created} onBusyChange={setSaving} />}
      </Sheet>
    </div>
  )
}
