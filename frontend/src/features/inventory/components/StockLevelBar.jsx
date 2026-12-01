import { STOCK_STATUS, thresholdText } from '@/features/inventory/display'

/**
 * 기준 대비 위치 (서버 재고 줄) — 0 부터 목표 확보 수량(targetQty)까지의 막대, 발주 검토 기준(reorderPoint)에 세로선
 *   기준이 없거나 수량을 모르면 그리지 않는다 (서버에 없는 값을 화면이 만들지 않는다). 음수는 0으로 그린다
 * @param labels 막대 아래 숫자 글자. 좁은 표 칸에서는 끄고 옆 칸의 이유 글자로 대신한다
 */
export default function StockLevelBar({ row, className = '', labels = true }) {
  const target = Number(row?.targetQty)
  const qty = row?.estimatedQty
  if (!(target > 0) || qty === null || qty === undefined) return null
  const pct = (value) => Math.max(0, Math.min((Number(value) / target) * 100, 100))
  const hasPoint = row.reorderPoint !== null && row.reorderPoint !== undefined
  const label = `목표 ${thresholdText(row.targetQty, row.unit)}${hasPoint ? ` · 검토 기준 ${thresholdText(row.reorderPoint, row.unit)}` : ''}`

  return (
    <div className={`flex flex-col gap-1 ${className}`}>
      <div role="img" aria-label={`${label} 대비 위치`} className="relative h-2.5 rounded-full bg-[#E5E7EB]">
        <span className={`absolute inset-y-0 left-0 rounded-full ${STOCK_STATUS[row.status]?.bar ?? 'bg-[#9CA3AF]'}`} style={{ width: `${pct(qty)}%` }} />
        {hasPoint && <span aria-hidden="true" className="absolute -inset-y-1 w-0.5 rounded bg-[#374151]" style={{ left: `${pct(row.reorderPoint)}%` }} />}
      </div>
      {labels && (
        <div aria-hidden="true" className="num flex justify-between gap-2 text-[12px] whitespace-nowrap text-[#4B5563]">
          <span>{hasPoint ? `검토 기준 ${thresholdText(row.reorderPoint, row.unit)}` : '0'}</span>
          <span className="font-medium">목표 {thresholdText(row.targetQty, row.unit)}</span>
        </div>
      )}
    </div>
  )
}
