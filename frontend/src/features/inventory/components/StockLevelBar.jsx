import { STOCK_STATUS, incomingText, rowThresholdText } from '@/features/inventory/display'

/**
 * 기준 대비 위치 (서버 재고 줄) — 0 부터 목표 확보 수량(targetQty)까지의 막대, 발주 검토 기준(reorderPoint)에 세로선
 *   기준이 없거나 수량을 모르면 그리지 않는다 (서버에 없는 값을 화면이 만들지 않는다). 음수는 0으로 그린다
 *   입고 예정(incomingQty)이 있으면 남은 양 뒤에 옅은 파란 구간으로 이어 그리고 막대 아래에 글자로 알린다 (이미 주문한 품목을 또 주문하지 않게)
 * @param labels 막대 아래 숫자 글자 (검토 기준 · 목표, 추정 재고와 같은 핵심 단위)
 * @param incomingLabel 입고 예정 글자 줄. 품목 상세처럼 입고 예정을 따로 쓰는 화면은 false
 */
export default function StockLevelBar({ row, className = '', labels = true, incomingLabel = true }) {
  const target = Number(row?.targetQty)
  const qty = row?.estimatedQty
  if (!(target > 0) || qty === null || qty === undefined) return null
  const pct = (value) => Math.max(0, Math.min((Number(value) / target) * 100, 100))
  const hasPoint = row.reorderPoint !== null && row.reorderPoint !== undefined
  const incoming = incomingText(row)
  const label = `목표 ${rowThresholdText(row.targetQty, row)}${hasPoint ? ` · 검토 기준 ${rowThresholdText(row.reorderPoint, row)}` : ''}`

  return (
    <div className={`flex flex-col gap-1 ${className}`}>
      <div role="img" aria-label={`${label} 대비 위치${incoming ? ` · ${incoming}` : ''}`} className="relative h-2.5 rounded-full bg-[#E5E7EB]">
        {/* 입고 예정 구간: 0 ~ 남은 양 + 입고 예정까지 깔고, 그 위에 남은 양 막대를 덮는다 */}
        {incoming && (
          <span
            className="absolute inset-y-0 left-0 rounded-full bg-woori-sky/50"
            style={{ width: `${pct(Math.max(Number(qty), 0) + Number(row.incomingQty))}%` }}
          />
        )}
        <span className={`absolute inset-y-0 left-0 rounded-full ${STOCK_STATUS[row.status]?.bar ?? 'bg-[#9CA3AF]'}`} style={{ width: `${pct(qty)}%` }} />
        {hasPoint && <span aria-hidden="true" className="absolute -inset-y-1 w-0.5 rounded bg-[#374151]" style={{ left: `${pct(row.reorderPoint)}%` }} />}
      </div>
      {labels && (
        <div aria-hidden="true" className="num flex justify-between gap-2 text-[12px] whitespace-nowrap text-[#4B5563]">
          <span>{hasPoint ? `검토 기준 ${rowThresholdText(row.reorderPoint, row)}` : '0'}</span>
          <span className="font-medium">목표 {rowThresholdText(row.targetQty, row)}</span>
        </div>
      )}
      {/* 진한 파랑 #1E5BB8: 흰 바탕 대비 약 6.4:1 (12px 글자 AA) */}
      {incomingLabel && incoming && <p aria-hidden="true" className="num truncate text-[12px] font-bold text-[#1E5BB8]">{incoming}</p>}
    </div>
  )
}
