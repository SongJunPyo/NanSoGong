import { Tooltip } from '@/components/ui/tooltip'
import { reorderBasisLines } from '@/features/inventory/display'

/**
 * 발주 검토 기준 옆 ⓘ (#327) — 누르거나(앱) 올리면(웹) 근거를 말풍선으로 보여 준다
 *   보호 기간 · 예상 소모 · 예측 오차 95% (또는 과거 실제 소모 95%) · 표본 · 예측 버전 · 사용량 범위 · 계산 시각
 *   표 칸에 긴 글을 넣으면 잘려서 여기로 뺐다
 * @param row 재고 현황 줄 또는 부족 기준 설정 응답 (reorderPoint · unit · policy · reorderMode | mode)
 * @param extra 근거 앞에 붙일 줄 [{ label, value }] — 웹 재고 표는 이유 · 목표 · 재고 계산 시각을 여기서 보여 준다
 */
export default function ReorderBasisTip({ row, side = 'top', extra = [] }) {
  const lines = [...extra.filter((line) => line.value), ...reorderBasisLines(row)]
  return (
    <Tooltip label="발주 검토 기준 근거 보기" side={side}>
      <dl className="flex min-w-[200px] flex-col gap-1">
        {lines.map((line) => (
          <div key={line.label} className="flex items-start gap-3">
            <dt className="shrink-0 text-white/70">{line.label}</dt>
            <dd className="num ml-auto text-right font-bold">{line.value}</dd>
          </div>
        ))}
      </dl>
    </Tooltip>
  )
}
