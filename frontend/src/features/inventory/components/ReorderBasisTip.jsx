import { Tooltip } from '@/components/ui/tooltip'
import { reorderBasisExplain } from '@/features/inventory/display'

/**
 * 발주 검토 기준 옆 ⓘ (#327) — 누르거나(앱) 올리면(웹) 왜 이 수량을 부족 기준으로 정했는지 짧게 설명한다
 *   설명 한두 문장 + 사장님이 고칠 수 있는 안내(배송 기간 가정 · 예측 없는 메뉴)만. 내부 값(예측 버전 · 표본 등)은 넣지 않는다
 * @param row 재고 현황 줄 또는 부족 기준 설정 응답 (reorderPoint · unit · policy · reorderMode | mode)
 * @param extra 설명 아래 붙일 줄 [{ label, value }] — 웹 재고 표는 이유 · 목표 · 재고 계산 시각을 여기서 보여 준다
 */
export default function ReorderBasisTip({ row, side = 'top', extra = [] }) {
  const { summary, notes } = reorderBasisExplain(row)
  const lines = extra.filter((line) => line.value)
  return (
    <Tooltip label="부족 기준 설명 보기" side={side}>
      <div className="flex min-w-[200px] flex-col gap-2">
        <p>{summary}</p>
        {notes.map((note) => (
          <p key={note} className="text-white/80">
            {note}
          </p>
        ))}
        {lines.length > 0 && (
          <dl className="flex flex-col gap-1 border-t border-white/20 pt-2">
            {lines.map((line) => (
              <div key={line.label} className="flex items-start gap-3">
                <dt className="shrink-0 text-white/70">{line.label}</dt>
                <dd className="num ml-auto text-right font-bold">{line.value}</dd>
              </div>
            ))}
          </dl>
        )}
      </div>
    </Tooltip>
  )
}
