import { useState } from 'react'
import { won } from '@/lib/format'
import { changeText } from '@/features/menu/menuModel'

export const MENU_SALES_PREVIEW_COUNT = 5
const COLUMNS = [{ key: 'quantity', label: '판매 수량' }, { key: 'revenue', label: '매출액' }, { key: 'changeRate', label: '증감률' }]

/** 서버 원본 수치만 정렬한다. 미확인 값은 정렬 방향과 관계없이 마지막에 둔다. */
export default function MenuSalesTable({ rows }) {
  const [sort, setSort] = useState('quantity')
  const [ascending, setAscending] = useState(false)
  const [expanded, setExpanded] = useState(false)
  const sorted = [...rows].sort((a, b) => {
    if (a[sort] == null) return b[sort] == null ? a.menuId - b.menuId : 1
    if (b[sort] == null) return -1
    return (Number(a[sort]) - Number(b[sort])) * (ascending ? 1 : -1) || a.menuId - b.menuId
  })
  const choose = (key) => { if (sort === key) setAscending(!ascending); else { setSort(key); setAscending(false) } }
  return <section className="min-w-0 rounded-card border border-line bg-white p-3">
    <p className="mb-3 text-caption font-bold text-ink">{COLUMNS.find((column) => column.key === sort).label} · {ascending ? '오름차순' : '내림차순'}</p>
    <table className="w-full table-fixed text-[11px] text-ink">
      <thead><tr className="border-b border-line"><th scope="col" className="w-[34%] py-2 text-left">메뉴</th>{COLUMNS.map((column) => <th key={column.key} scope="col" aria-sort={sort === column.key ? ascending ? 'ascending' : 'descending' : 'none'} className="text-right"><button type="button" onClick={() => choose(column.key)} className="min-h-8 font-bold text-woori-deep">{column.label}{sort === column.key ? ascending ? ' ↑' : ' ↓' : ''}</button></th>)}</tr></thead>
      <tbody>{sorted.slice(0, expanded ? undefined : MENU_SALES_PREVIEW_COUNT).map((row) => <tr key={row.menuId} className="border-b border-line last:border-0"><th scope="row" className="break-words py-3 pr-2 text-left font-medium">{row.name}</th><td className="num text-right">{row.quantity == null ? '—' : won(row.quantity)}</td><td className="num break-words text-right">{row.revenue == null ? '—' : won(row.revenue)}</td><td className="num text-right">{row.changeRate == null ? '—' : changeText(row.changeRate)}</td></tr>)}</tbody>
    </table>
    {!rows.length && <p className="py-4 text-caption text-ink-sub">판매 자료가 없습니다.</p>}
    {rows.length > MENU_SALES_PREVIEW_COUNT && <button type="button" onClick={() => setExpanded(!expanded)} aria-expanded={expanded} className="mt-2 min-h-8 text-caption font-bold text-woori-deep">{expanded ? '접기' : '더 보기'}</button>}
  </section>
}
