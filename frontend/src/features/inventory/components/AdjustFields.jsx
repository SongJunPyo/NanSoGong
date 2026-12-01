import { Label } from '@/components/common/ui'
import { InlineError } from '@/components/ui/inline-error'
import { useStockSummaries } from '@/features/inventory/queries'
import { toLocalInputValue } from '@/features/inventory/display'

const INPUT = 'h-[52px] w-full min-w-0 rounded-input bg-surface-muted px-4 text-body font-medium text-ink outline-none focus:ring-2 focus:ring-woori-blue'

/**
 * 실사 · 폐기 · 손실의 품목 고르기 — 목록에서 오지 않아 주소에 ?item= 이 없을 때만 쓴다.
 * 초기 재고가 있는 사용 중 품목만 고를 수 있다 (초기 재고가 없으면 서버가 400)
 */
export function ItemPicker({ value, onChange }) {
  const stocks = useStockSummaries({ active: true })
  const rows = (stocks.data?.content ?? []).filter((row) => row.status !== 'NOT_INITIALIZED')
  return (
    <label className="flex flex-col gap-2">
      <Label>품목</Label>
      <select value={value ?? ''} onChange={(e) => onChange(Number(e.target.value))} disabled={!stocks.isSuccess} className={INPUT}>
        <option value="" disabled>
          {stocks.isError ? stocks.error.message : stocks.isSuccess ? '품목을 골라 주세요' : '품목을 불러오는 중이에요'}
        </option>
        {rows.map((row) => (
          <option key={row.itemId} value={row.itemId}>
            {row.name}
          </option>
        ))}
      </select>
    </label>
  )
}

/** 일시 칸 (이 기기 시간). 미래는 고를 수 없다 (서버도 미래 시각을 거절한다) */
export function DateTimeField({ id, label, value, onChange, error, errorId }) {
  return (
    <div className="flex flex-col gap-2">
      <label htmlFor={id}>
        <Label>{label}</Label>
      </label>
      <input
        id={id}
        type="datetime-local"
        step={1}
        value={value}
        max={toLocalInputValue()}
        onChange={(e) => onChange(e.target.value)}
        aria-invalid={error ? true : undefined}
        aria-describedby={error ? errorId : undefined}
        className={`${INPUT} ${error ? 'ring-[1.5px] ring-danger' : ''}`}
      />
      <InlineError id={errorId}>{error}</InlineError>
    </div>
  )
}

/** 메모 칸 (서버 255자) */
export function MemoField({ value, onChange, placeholder = '예: 마감 후 셈' }) {
  return (
    <label className="flex flex-col gap-2">
      <Label>메모 (선택)</Label>
      <input value={value} onChange={(e) => onChange(e.target.value)} maxLength={255} placeholder={placeholder}
        className={`${INPUT} placeholder:font-normal placeholder:text-ink-mute`} />
    </label>
  )
}
