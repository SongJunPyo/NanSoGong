import { useState } from 'react'
import { Link } from 'react-router-dom'
import { Button } from '@/components/common/ui'
import { Modal } from '@/components/ui/modal'
import { QuantityInput } from '@/components/ui/quantity-input'
import { InlineError } from '@/components/ui/inline-error'
import { toast } from '@/components/ui/toast'
import { won } from '@/lib/format'
import { newId } from '@/utils/id'
import { useInventoryItem, usePurchaseNeed } from '@/features/inventory/queries'
import { useRequestStockOrder } from '@/features/purchase/queries'

const QTY_ID = 'order-plan-qty'
const QTY_ERROR_ID = 'order-plan-qty-error'

/**
 * 부족 품목의 발주안 팝업 — 공급처 · 단가 · 수량(사장님이 고칠 수 있다) · 총금액
 *   공급처 · 추천 수량: 발주 필요량 API (domain.md 발주 필요량), 단가: 품목의 구매 단가(1 구매 단위). 총금액 = 수량 × 단가 (배송비 빼고)
 *   [주문]: 발주 현황(목업)에 '주문 완료'로 올린다 → 입고 확인까지 이어진다. 실제 거래처 전송 · 서버 발주는 아직 없다
 *   [대안 탐색]: 동작을 아직 정하지 않아 안내만 띄운다
 * @param row 재고 현황 줄 (닫혀 있으면 null)
 */
export default function OrderPlanModal({ row, onClose }) {
  // 품목마다 새로 연다 (고친 수량 · 요청 id 를 다른 품목에 남기지 않게)
  return row ? <PlanModal key={row.itemId} row={row} onClose={onClose} /> : null
}

function PlanModal({ row, onClose }) {
  const need = usePurchaseNeed(row.itemId)
  const item = useInventoryItem(row.itemId)
  const order = useRequestStockOrder()
  const [requestId] = useState(() => newId()) // 두 번 눌러도 · 다시 시도해도 한 번만 주문된다
  const [edited, setEdited] = useState(null) // 사장님이 고친 수량 (null = 추천 수량 그대로)

  const loading = need.isPending || item.isPending
  const error = need.error ?? item.error
  const unit = need.data?.purchaseUnit ?? item.data?.purchaseUnit ?? ''
  const suggested = need.data?.orderQty === null || need.data?.orderQty === undefined ? null : Number(need.data.orderQty)
  const qty = edited ?? (suggested && suggested > 0 ? suggested : '')
  const price = item.data?.packPrice === null || item.data?.packPrice === undefined ? null : Number(item.data.packPrice)
  const supplier = need.data?.supplierName ?? null
  const qtyError = qty === '' ? '주문할 수량을 입력해 주세요' : !Number.isInteger(qty) || qty < 1 ? `1${unit} 이상 정수로 입력해 주세요` : ''
  const total = price !== null && !qtyError ? qty * price : null
  const canOrder = !loading && !error && supplier !== null && !qtyError

  const submit = () => {
    order.mutate(
      { requestId, plan: { itemId: row.itemId, name: row.name, supplier, unitPrice: price, qty, unit, leadTimeDays: need.data?.leadTimeDays ?? null } },
      {
        onSuccess: () => {
          toast(`${row.name} ${qty.toLocaleString('ko-KR')}${unit} 주문을 넣었어요. 시연 데이터라 실제 재고에는 반영되지 않아요`, { tone: 'info' })
          onClose()
        },
        onError: (err) => toast(err.message, { tone: 'error' }),
      },
    )
  }

  return (
    <Modal
      open
      onOpenChange={(open) => !open && onClose()}
      title={`${row.name} 발주안`}
      description="남은 재고와 목표 수량으로 계산했어요. 수량은 고칠 수 있어요."
      cancelLabel="닫기"
      confirmLabel="주문"
      confirmDisabled={!canOrder}
      confirmLoading={order.isPending}
      confirmLoadingText="주문하고 있어요"
      onConfirm={submit}
    >
      {loading ? (
        <p role="status" className="py-6 text-center text-label text-ink-sub">발주안을 계산하는 중이에요</p>
      ) : error ? (
        <p role="alert" className="text-label text-danger">{error.message}</p>
      ) : (
        <>
          <dl className="flex flex-col gap-3 rounded-input bg-surface-muted p-4 text-label">
            <PlanRow label="공급처" value={supplier} empty="주요 거래처 없음" />
            <PlanRow label="단가" value={price === null ? null : `${won(price)}원 / 1${unit}`} empty="구매 단가 없음" />
            <div className="flex flex-col gap-1.5">
              <div className="flex items-center gap-3">
                <dt>
                  <label htmlFor={QTY_ID} className="text-ink-sub">수량</label>
                </dt>
                <dd className="ml-auto">
                  <QuantityInput id={QTY_ID} value={qty} onChange={setEdited} min={1} unit={unit} invalid={!!qtyError} errorId={QTY_ERROR_ID} />
                </dd>
              </div>
              <InlineError id={QTY_ERROR_ID}>{qtyError}</InlineError>
              <p className="text-right text-caption text-ink-sub">
                {suggested === null ? '추천 수량을 계산하지 못했어요' : suggested === 0 ? '입고 예정으로 목표가 채워져요' : `추천 ${suggested.toLocaleString('ko-KR')}${unit}`}
              </p>
            </div>
            <div className="flex items-baseline gap-3 border-t border-line pt-3">
              <dt className="font-bold text-ink">총금액</dt>
              <dd className="num ml-auto text-h2 font-bold text-woori-deep">{total === null ? '—' : `${won(total)}원`}</dd>
            </div>
          </dl>
          <p className="-mt-2 text-caption text-ink-sub">배송비는 빠져 있어요.</p>
          {(supplier === null || price === null) && (
            <Link
              to={`/inventory/items/${row.itemId}/edit`}
              onClick={onClose}
              className="-mt-2 text-label font-bold text-woori-deep underline underline-offset-4"
            >
              품목 수정에서 {supplier === null ? '주요 거래처' : '구매 단가'} 정하기
            </Link>
          )}
        </>
      )}
      <Button variant="outline" onClick={() => toast('대안 탐색은 준비 중이에요', { tone: 'info' })}>
        대안 탐색
      </Button>
    </Modal>
  )
}

function PlanRow({ label, value, empty }) {
  return (
    <div className="flex items-baseline gap-3">
      <dt className="shrink-0 text-ink-sub">{label}</dt>
      <dd className={`num ml-auto min-w-0 truncate text-right font-bold ${value ? 'text-ink' : 'text-ink-mute'}`}>{value ?? empty}</dd>
    </div>
  )
}
