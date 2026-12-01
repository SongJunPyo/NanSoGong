import { Link } from 'react-router-dom'
import { Plus, Trash2 } from 'lucide-react'
import { useRecipeItems } from '@/features/menu/queries'
import { APPLIES_TO, draftUnitNote, unitLabel } from '@/features/menu/menuModel'

/**
 * 레시피 편집기. 재료는 매장의 사용 중 재고 품목에서만 고른다 (레시피 저장은 등록 품목만 받는다). 단위는 품목의 관리 단위를 따른다.
 * delta: 옵션 레시피 (기본 레시피 대비 증감량, 음수 가능). 레시피를 편집해도 재고 데이터는 바꾸지 않는다.
 */
export default function RecipeEditor({ rows, onChange, delta = false }) {
  const items = useRecipeItems()
  const list = items.data ?? []
  const update = (index, changes) => onChange(rows.map((row, position) => position === index ? { ...row, ...changes } : row))
  const inputClass = 'mt-1 h-11 w-full min-w-0 rounded-lg border border-line bg-white px-3 text-label text-ink outline-none focus:ring-2 focus:ring-woori-blue'
  return (
    <div className="flex flex-col gap-3">
      {items.error && <p role="alert" className="text-caption text-danger">재고 품목을 불러오지 못했어요. {items.error.message}</p>}
      {rows.length === 0 && <p className="rounded-input bg-surface-muted p-4 text-caption text-ink-sub">아직 재료가 없어요. 재료를 추가해 주세요.</p>}
      {rows.map((row, index) => {
        // 품목 목록을 다 받은 뒤에만 '사용 중지' 로 판단한다 (불러오는 중 · 실패에는 이름만 보여 준다)
        const known = list.some((item) => item.id === row.itemId)
        const inactive = items.isSuccess && !known
        return (
          <fieldset key={index} className="min-w-0 rounded-input bg-surface-muted p-3">
            <legend className="sr-only">재료 {index + 1}</legend>
            <div className="grid grid-cols-[minmax(0,1fr)_2.75rem] items-end gap-2">
              <label className="min-w-0 text-caption text-ink-sub">재고 품목
                <select aria-label={'재료 ' + (index + 1) + ' 재고 품목'} value={row.itemId ?? ''} onChange={(event) => {
                  const item = list.find((entry) => String(entry.id) === event.target.value)
                  update(index, item ? { itemId: item.id, name: item.name, unit: item.unit, note: draftUnitNote(row, item) } : { itemId: null })
                }} className={inputClass}>
                  <option value="">{row.itemId == null && row.name ? `'${row.name}' · 품목을 골라 주세요` : '품목 선택'}</option>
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
            {row.note && <p className="mt-2 text-caption text-warning">{row.note}</p>}
          </fieldset>
        )
      })}
      <button type="button" onClick={() => onChange([...rows, { itemId: null, name: '', unit: null, quantity: '', appliesTo: 'ALL' }])} className="inline-flex min-h-11 items-center justify-center gap-1 rounded-input border border-dashed border-woori-blue/40 px-3 text-label font-bold text-woori-blue focus-visible:outline-2 focus-visible:outline-woori-blue"><Plus size={16} aria-hidden="true" />재료 추가</button>
      <p className="text-caption text-ink-sub">{delta ? '기본 레시피에서 뺄 재료는 음수, 더할 재료는 양수로 입력해 주세요. ' : ''}목록에 없는 재료는 <Link to="/inventory/items/new/edit" className="font-bold text-woori-deep underline">재고에서 품목을 먼저 등록</Link>해 주세요. 메뉴를 등록해도 재고 수량은 생기지 않아요.</p>
    </div>
  )
}
