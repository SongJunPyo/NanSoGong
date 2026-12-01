import { QuantityInput } from '@/components/ui/quantity-input'
import { UNIT_LABEL, cleanDecimalInput, formatQty, hasPack, toBaseQty } from '@/features/inventory/display'

/**
 * 재고 수량 입력 (frontend.md 재고 수량 입력): [5] 팩 + [300] ml = 5,300ml
 *   구매 단위는 정수 스테퍼, 관리 단위는 소수 셋째 자리까지. 서버에는 합친 관리 단위만 보낸다 (환산은 입력하는 순간)
 *   포장 규격(packSize)이 없는 품목은 구매 단위 칸을 숨기고 관리 단위로만 받는다
 * @param value { packs: number|'', base: string }
 */
export default function StockQtyInput({ id, item, value, onChange, invalid = false, errorId }) {
  const unit = UNIT_LABEL[item.unit] ?? ''
  const pack = hasPack(item)
  const total = toBaseQty(value, item.packSize)
  const filled = value.packs !== '' || value.base !== ''

  const baseInput = (
    // flex-1 은 팩 칸 옆(가로)에 놓일 때만. 혼자 세로 상자에 들어가면 높이가 0 기준이 되어 납작해진다
    <div className={`flex h-[52px] min-w-0 ${pack ? 'flex-1' : ''} items-center rounded-input bg-surface-muted px-3 ${invalid ? 'ring-[1.5px] ring-danger' : 'focus-within:ring-2 focus-within:ring-woori-blue'}`}>
      <input
        id={pack ? `${id}-base` : id}
        type="text"
        inputMode="decimal"
        value={value.base}
        onChange={(e) => onChange({ ...value, base: cleanDecimalInput(e.target.value) })}
        placeholder="0"
        aria-label={pack ? `낱개 (${unit})` : undefined}
        aria-invalid={invalid || undefined}
        aria-describedby={invalid ? errorId : undefined}
        className="num w-full min-w-0 bg-transparent text-right text-body font-bold text-ink outline-none placeholder:font-normal placeholder:text-ink-mute"
      />
      <span className="ml-1.5 shrink-0 text-label text-ink-sub">{unit}</span>
    </div>
  )

  return (
    <div className="flex flex-col gap-2">
      {pack ? (
        <div className="flex flex-wrap items-center gap-2">
          <QuantityInput
            id={id}
            label={`${item.purchaseUnit} 수`}
            value={value.packs}
            onChange={(packs) => onChange({ ...value, packs })}
            unit={item.purchaseUnit}
            invalid={invalid}
            errorId={errorId}
          />
          <span aria-hidden="true" className="text-label text-ink-sub">+</span>
          {baseInput}
        </div>
      ) : (
        baseInput
      )}
      {pack && (
        <p aria-live="polite" className="num text-caption text-ink-sub">
          {filled && total !== null
            ? `= ${formatQty(total, item.unit)} (1${item.purchaseUnit} = ${formatQty(item.packSize, item.unit)})`
            : `1${item.purchaseUnit} = ${formatQty(item.packSize, item.unit)}. 뜯어서 쓰던 것은 낱개 칸에 ${unit}로 적어요`}
        </p>
      )}
    </div>
  )
}
