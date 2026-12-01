import { useState } from 'react'
import { Card, H2, Pill } from '@/components/common/ui'
import { toast } from '@/components/ui/toast'
import { useMenuActions } from '@/features/menu/queries'
import { menuState, seasonText } from '@/features/menu/menuModel'
import { MenuSelect, MenuTextField } from './MenuFields'

/** 메뉴 기록: 삭제 · 판매 중지 · 품절 · 시즌 외 메뉴. 삭제한 메뉴도 지난 판매 · POS 연결을 그대로 갖고 있어서 복구할 수 있다 */
export default function MenuHistory({ menus = [], onEdit }) {
  const [search, setSearch] = useState('')
  const [status, setStatus] = useState('ALL')
  const [error, setError] = useState('')
  const action = useMenuActions()
  const records = menus.filter((menu) => {
    const state = menuState(menu)
    return state.code !== 'SELLING' && (status === 'ALL' || state.code === status) && menu.name.toLowerCase().includes(search.trim().toLowerCase())
  })
  const resume = async (menu) => {
    setError('')
    try {
      if (menu.deletedAt) await action.mutateAsync((api, storeId) => api.restoreMenu(storeId, menu.id))
      else await action.mutateAsync((api, storeId) => api.changeSaleStatus(storeId, menu.id, 'ON_SALE'))
      toast(menu.deletedAt ? '메뉴를 복구했어요. 판매 상태와 POS 연결은 삭제 전 그대로예요.' : '판매 중으로 바꿨어요.')
    } catch (err) { setError(err.message) }
  }
  return (
    <Card tone="line" gap="gap-4" pad="p-4 sm:p-5">
      <div><H2>메뉴 기록</H2><p className="mt-1 text-caption text-ink-sub">삭제 · 판매 중지 · 품절 · 시즌 외 메뉴예요. 지난 판매 기록과 POS 연결은 그대로 남아 있어요.</p></div>
      <div className="grid gap-3 sm:grid-cols-2"><MenuTextField label="메뉴 기록 검색" value={search} onChange={(event) => setSearch(event.target.value)} placeholder="메뉴명" /><MenuSelect label="기록 상태" value={status} onChange={(event) => setStatus(event.target.value)}><option value="ALL">전체 기록</option><option value="DELETED">삭제된 메뉴</option><option value="PAUSED">판매 중지 메뉴</option><option value="SOLD_OUT">품절 메뉴</option><option value="OFF_SEASON">시즌 외 메뉴</option></MenuSelect></div>
      {error && <p role="alert" className="text-caption text-danger">{error}</p>}
      <ul className="divide-y divide-line">{records.map((menu) => {
        const state = menuState(menu)
        return <li key={menu.id} className="flex flex-wrap items-center justify-between gap-3 py-4">
          <div><div className="flex flex-wrap items-center gap-2"><strong className="text-label text-ink">{menu.name}</strong><Pill tone={state.tone}>{state.label}</Pill></div><p className="mt-1 text-caption text-ink-sub">{menu.posConnected ? 'POS 연결됨' : 'POS 미연결'} · 판매 기간 {seasonText(menu)}{menu.deletedAt ? ' · 삭제 ' + menu.deletedAt.slice(0, 10) : ''}</p></div>
          <div className="flex gap-2">
            {!menu.deletedAt && <button type="button" onClick={() => onEdit(menu)} className="min-h-11 rounded-lg border border-line px-3 py-2 text-caption text-ink">상세 · 기간 수정</button>}
            {state.code !== 'OFF_SEASON' && <button type="button" disabled={action.isPending} onClick={() => resume(menu)} className="min-h-11 rounded-lg bg-woori-tint px-3 py-2 text-caption font-bold text-woori-deep disabled:opacity-50">{menu.deletedAt ? '복구' : state.code === 'SOLD_OUT' ? '품절 해제' : '판매 재개'}</button>}
          </div>
        </li>
      })}</ul>
      {!records.length && <p role="status" className="py-8 text-center text-label text-ink-sub">조건에 맞는 메뉴 기록이 없어요.</p>}
    </Card>
  )
}
