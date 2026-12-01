import { useMenuCost } from '@/features/menu/queries'
import { COST_STATUS_LABEL } from '@/features/menu/menuModel'
import { won } from '@/lib/format'

/**
 * 메뉴 원가 · 원가율 · 1개당 매출총이익 (UF-15 4단계). 서버가 지금 레시피 × 지금 단가로 계산한다.
 * 단가가 없는 품목이 있으면 원가를 만들지 않고 보완할 품목을 보여 준다.
 */
export default function MenuCostSummary({ menuId }) {
  const cost = useMenuCost(menuId)
  if (cost.isPending) return <p className="text-caption text-ink-sub">원가를 계산하고 있어요…</p>
  if (cost.error) return <p role="alert" className="text-caption text-danger">원가를 불러오지 못했어요. {cost.error.message}</p>
  const data = cost.data
  if (data.status !== 'COMPLETE') {
    const missing = data.lines.filter((line) => data.missingCostItemIds.includes(line.itemId)).map((line) => line.itemName)
    return (
      <div className="rounded-lg bg-white p-3 text-caption">
        <p className="font-bold text-warning">원가 {COST_STATUS_LABEL[data.status]}</p>
        <p className="mt-1 text-ink-sub">{data.status === 'NO_RECIPE' ? '레시피를 등록하면 원가를 계산해요.' : '단가가 없는 품목: ' + missing.join(', ') + ' · 재고 품목에서 단가를 입력해 주세요.'}</p>
      </div>
    )
  }
  return (
    <dl className="grid grid-cols-3 gap-2 rounded-lg bg-white p-3 text-caption">
      <div><dt className="text-ink-sub">원가</dt><dd className="num mt-1 font-bold text-ink">{won(Math.round(Number(data.cost)))}원</dd></div>
      <div><dt className="text-ink-sub">원가율</dt><dd className="num mt-1 font-bold text-ink">{data.costRate == null ? '확인 불가' : Number(data.costRate).toFixed(1) + '%'}</dd></div>
      <div><dt className="text-ink-sub">1개당 이익</dt><dd className="num mt-1 font-bold text-woori-deep">{data.grossProfit == null ? '확인 불가' : won(Math.round(Number(data.grossProfit))) + '원'}</dd></div>
    </dl>
  )
}
