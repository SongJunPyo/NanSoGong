import { useState } from 'react'
import { Button } from '@/components/common/ui'
import { InlineError } from '@/components/ui/inline-error'
import { QuantityInput } from '@/components/ui/quantity-input'
import { SegmentedControl } from '@/components/ui/segmented-control'
import { Sheet } from '@/components/ui/sheet'
import { toast } from '@/components/ui/toast'
import StockQtyInput from '@/features/inventory/components/StockQtyInput'
import { REORDER_MODE_LABEL, hasPack, reorderSettingBody, thresholdText, toPackCount } from '@/features/inventory/display'
import { useReorderSetting, useSaveReorderSetting } from '@/features/inventory/queries'

const MODES = Object.entries(REORDER_MODE_LABEL).map(([value, label]) => ({ value, label }))
const MAX_BUFFER_DAYS = 7

/** 저장된 직접 지정 수량 → 입력 칸 값. 포장 규격이 있고 딱 떨어지면 팩으로, 아니면 관리 단위로 */
function qtyInput(setting) {
  const qty = setting?.manualReorderPoint
  if (qty === null || qty === undefined) return { packs: '', base: '' }
  if (hasPack(setting) && Number(qty) % Number(setting.packSize) === 0) return { packs: toPackCount(qty, setting.packSize), base: '' }
  return { packs: '', base: String(Number(qty)) }
}

/**
 * 발주 검토 기준 바꾸기 (#327) — 품목 상세에서 연다
 *   자동: 배송 기간 + 여유 일수 동안 쓸 양 + 예측이 빗나갈 몫. 여유 일수(0 ~ 7일)만 바꾼다
 *   직접 지정: "5팩 이하면 부족" 처럼 수량을 정한다 (서버에는 관리 단위로 보낸다). 매일 계산이 덮어쓰지 않는다
 */
export default function ReorderSettingSheet({ open, onOpenChange, itemId }) {
  const setting = useReorderSetting(itemId, { enabled: open })
  return (
    <Sheet
      open={open}
      onOpenChange={onOpenChange}
      title="발주 검토 기준 바꾸기"
      description="추정 재고가 이 기준 이하이면 '부족'으로 알려 드려요."
    >
      {setting.isError && <p className="text-label text-danger">{setting.error.message}</p>}
      {setting.isPending && <p role="status" className="py-6 text-center text-label text-ink-sub">불러오는 중이에요</p>}
      {/* 열 때만 그린다: 열 때마다 저장된 값으로 새로 채운다. 저장 뒤 다시 읽어도 폼을 새로 그리지 않는다
          (새로 그리면 저장 결과 콜백 — 닫기 · 알림 — 이 사라진다) */}
      {open && setting.data && (
        <ReorderSettingForm itemId={itemId} data={setting.data} onSaved={() => onOpenChange(false)} />
      )}
    </Sheet>
  )
}

function ReorderSettingForm({ itemId, data, onSaved }) {
  const save = useSaveReorderSetting()
  const [form, setForm] = useState(() => ({ mode: data.mode, bufferDays: data.bufferDays, qty: qtyInput(data) }))
  const [error, setError] = useState('')
  const change = (patch) => {
    setForm((prev) => ({ ...prev, ...patch }))
    setError('')
  }

  const submit = () => {
    const body = reorderSettingBody(form, data)
    if (!body) {
      setError('직접 정할 수량을 입력해 주세요')
      return
    }
    if (!Number.isInteger(body.bufferDays) || body.bufferDays < 0 || body.bufferDays > MAX_BUFFER_DAYS) {
      setError(`여유 일수는 0 ~ ${MAX_BUFFER_DAYS}일로 정해 주세요`)
      return
    }
    save.mutate(
      { itemId, ...body },
      {
        onSuccess: () => {
          toast('발주 검토 기준을 저장했어요')
          onSaved()
        },
        onError: (err) => setError(err.message ?? '저장하지 못했어요. 잠시 뒤 다시 시도해 주세요'),
      },
    )
  }

  return (
    <div className="flex flex-col gap-5">
      <SegmentedControl label="기준 정하는 방법" items={MODES} value={form.mode} onChange={(mode) => change({ mode })} />

      {form.mode === 'AUTO' ? (
        <div className="flex flex-col gap-2">
          <label htmlFor="reorder-buffer" className="text-label font-bold text-ink">여유 일수</label>
          <p className="text-caption text-ink-sub">배송 기간에 며칠을 더 버틸지 정해요. 늘리면 기준이 높아져요.</p>
          <QuantityInput id="reorder-buffer" value={form.bufferDays} min={0} max={MAX_BUFFER_DAYS} unit="일"
            onChange={(bufferDays) => change({ bufferDays: bufferDays === '' ? '' : Number(bufferDays) })}
            invalid={Boolean(error)} errorId="reorder-error" />
          <p className="text-caption text-ink-sub">
            지금 자동 계산값: <b className="text-ink">{thresholdText(data.autoReorderPoint, data.unit)}</b>
            {data.bufferDays !== form.bufferDays && ' (저장하면 다시 계산해요)'}
          </p>
        </div>
      ) : (
        <div className="flex flex-col gap-2">
          <label htmlFor="reorder-qty" className="text-label font-bold text-ink">이만큼 이하면 부족</label>
          <StockQtyInput id="reorder-qty" item={data} value={form.qty} onChange={(qty) => change({ qty })}
            invalid={Boolean(error)} errorId="reorder-error" />
          <p className="text-caption text-ink-sub">
            직접 정한 기준은 매일 계산이 바꾸지 않아요. 참고: 자동 계산값 {thresholdText(data.autoReorderPoint, data.unit)}
          </p>
        </div>
      )}
      <InlineError id="reorder-error">{error}</InlineError>
      <Button onClick={submit} disabled={save.isPending}>
        {save.isPending ? '저장하는 중' : '저장'}
      </Button>
    </div>
  )
}
