import { useState } from 'react'
import { ArrowDown, ArrowUp } from 'lucide-react'
import { won } from '@/lib/format'
import { changeText } from '@/features/menu/menuModel'

export const MENU_SALES_PREVIEW_COUNT = 5
const COLUMNS = [{ key: 'quantity', label: '판매 수량' }, { key: 'revenue', label: '매출액' }, { key: 'changeRate', label: '증감률' }]

/** 선택 지표만 표시한다. 행 번호는 현재 정렬 순서이며 미확인 값은 항상 마지막이다. */
export default function MenuSalesTable({ rows }) {
  const [sort, setSort] = useState('quantity')
  const [ascending, setAscending] = useState(false)
  const [expanded, setExpanded] = useState(false)
  const sorted = [...rows].sort((a, b) => {
    if (a[sort] == null) return b[sort] == null ? a.menuId - b.menuId : 1
    if (b[sort] == null) return -1
    return (Number(a[sort]) - Number(b[sort])) * (ascending ? 1 : -1) || a.menuId - b.menuId
  })
  const column = COLUMNS.find((item) => item.key === sort)
  const Direction = ascending ? ArrowUp : ArrowDown
  const value = (row) => row[sort] == null ? '—' : sort === 'changeRate' ? changeText(row[sort]) : `${won(row[sort])}${sort === 'revenue' ? '원' : '개'}`
  return <section className="min-w-0 rounded-card border border-line bg-white p-3">
    <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
      <button type="button" aria-label={`${column.label} ${ascending ? '오름차순' : '내림차순'}, 정렬 방향 바꾸기`} onClick={() => setAscending(!ascending)} className="inline-flex min-h-8 items-center gap-1 text-[11px] font-bold text-ink-sub">{column.label} · {ascending ? '오름차순' : '내림차순'}<Direction size={13} aria-hidden="true" /></button>
      <div role="group" aria-label="메뉴 판매 지표" className="flex gap-1">{COLUMNS.map((item) => <button key={item.key} type="button" aria-pressed={sort === item.key} onClick={() => { setSort(item.key); setExpanded(false) }} className={`min-h-8 rounded-lg px-2 text-[12px] font-bold focus-visible:outline-2 focus-visible:outline-woori-blue ${sort === item.key ? 'bg-woori-tint text-woori-deep' : 'text-ink-sub hover:bg-surface-muted'}`}>{item.label}</button>)}</div>
    </div>
    <table className="w-full table-fixed text-[14px] text-ink">
      <thead><tr className="border-b border-line text-[12px] text-ink-sub"><th scope="col" className="w-7 py-2 text-left"><span className="sr-only">순서</span></th><th scope="col" className="py-2 text-left">메뉴</th><th scope="col" aria-sort={ascending ? 'ascending' : 'descending'} className="w-[35%] text-right">{column.label}</th></tr></thead>
      <tbody>{sorted.slice(0, expanded ? undefined : MENU_SALES_PREVIEW_COUNT).map((row, index) => <tr key={row.menuId} className="border-b border-line last:border-0"><td className="num py-3 text-[12px] text-ink-sub">{index + 1}</td><th scope="row" className="break-words py-3 pr-2 text-left font-semibold">{row.name}</th><td className={`num py-3 text-right font-semibold ${sort === 'changeRate' ? Number(row.changeRate) < 0 ? 'text-woori-blue' : Number(row.changeRate) > 0 ? 'text-danger' : '' : ''}`}>{value(row)}</td></tr>)}</tbody>
    </table>
    {!rows.length && <p className="py-4 text-caption text-ink-sub">판매 자료가 없습니다.</p>}
    {rows.length > MENU_SALES_PREVIEW_COUNT && <button type="button" onClick={() => setExpanded(!expanded)} aria-expanded={expanded} className="mt-2 min-h-8 text-caption font-bold text-woori-deep">{expanded ? '접기' : '더 보기'}</button>}
  </section>
}
