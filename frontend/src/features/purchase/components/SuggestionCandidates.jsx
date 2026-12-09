import { useState } from 'react'
import { Button, Divider, KV, Pill } from '@/components/common/ui'
import { ButtonLoading } from '@/components/ui/loading'
import { Sheet, SheetRadioList } from '@/components/ui/sheet'
import { QuantityInput } from '@/components/ui/quantity-input'
import { InlineError } from '@/components/ui/inline-error'
import { toast } from '@/components/ui/toast'
import { won } from '@/lib/format'
import { EDIT_REASONS, arrivalText, editLines } from '@/features/purchase/suggestionModel'
import { useEditSuggestion } from '@/features/purchase/suggestionQueries'

// 발주 제안 상세(24-1)와 한 번에 주문하기의 발주 수정 화면(24-7)이 같이 쓰는 부품: 후보 카드 · 수량 고치기

/** 후보 하나 — 누르면 고른다 (라디오) */
export function CandidateCard({ view, purchaseUnit, recommended, selected, disabled, onSelect }) {
  return (
    <label
      className={`flex cursor-pointer flex-col gap-2 rounded-card border p-4 transition-colors ${
        selected ? 'border-woori-deep bg-woori-tint/40 ring-1 ring-woori-deep' : 'border-line bg-white'
      } ${disabled ? 'cursor-default opacity-80' : ''}`}
    >
      <input type="radio" name="candidate" value={view.id} checked={selected} disabled={disabled} onChange={onSelect} className="sr-only" />
      <div className="flex flex-wrap items-center gap-1.5">
        <span className="text-label font-bold text-ink">{view.place}</span>
        {recommended && <Pill tone="blue">추천</Pill>}
        {view.altReason ? <Pill tone="gray">대안</Pill> : <Pill tone="gray">{view.manual ? '단골 가게' : '주 거래처'}</Pill>}
        {view.partner && <Pill tone="gray">새 쇼핑몰</Pill>}
      </div>
      <p className="text-body text-ink">{view.productName}</p>
      {view.sellerName && <p className="text-caption text-ink-sub">판매자 {view.sellerName}</p>}
      {view.altReason && <p className="rounded-input bg-warning-bg px-3 py-2 text-caption text-warning">{view.altReason}</p>}
      <Divider />
      {view.manual ? (
        <>
          <KV label="수량" value={`${view.qty.toLocaleString('ko-KR')}${purchaseUnit}`} />
          <KV label="예상 단가" value={view.unitPrice === null ? '산 적 없음 · 주문 뒤 입력' : `${won(view.unitPrice)}원 (지난 주문 기준)`} />
          {view.total !== null && (
            <div className="flex items-baseline justify-between">
              <span className="text-label font-bold text-ink">예상 금액</span>
              <span className="num text-h2 font-bold text-woori-deep">{won(view.total)}원</span>
            </div>
          )}
          <p className="text-caption text-ink-sub">단골 가게라 승인하면 전화 · 문자로 주문하고 실제 금액을 입력해요</p>
        </>
      ) : (
        <>
          <KV label="단가" value={view.unitPrice === null ? '—' : `${won(view.unitPrice)}원 × ${view.qty.toLocaleString('ko-KR')}개`} />
          <KV label="배송비" value={`${won(view.shippingFee)}원`} />
          <div className="flex items-baseline justify-between">
            <span className="text-label font-bold text-ink">총액</span>
            <span className="num text-h2 font-bold text-woori-deep">{view.total === null ? '—' : `${won(view.total)}원`}</span>
          </div>
        </>
      )}
      <p className="text-caption text-ink-sub">{arrivalText(view.expectedArrival)}</p>
    </label>
  )
}

/**
 * 수량 고치기 — 후보마다 수량 + 이유 (OTHER 면 설명 필수). 저장하면 새 버전이 생긴다
 * @param onSaved (새 버전) → 저장 뒤 갈 곳은 부르는 화면이 정한다 (상세는 새 버전으로, 발주 수정 화면은 묶음으로)
 */
export function EditSheet({ suggestion, views, purchaseUnit, onClose, onSaved }) {
  const edit = useEditSuggestion()
  const [qty, setQty] = useState({})
  const [reason, setReason] = useState('')
  const [reasonText, setReasonText] = useState('')
  const candidates = suggestion.payload?.candidates ?? []

  let lines = null
  let error = ''
  try {
    lines = editLines(candidates, qty)
  } catch (e) {
    error = e.message
  }
  const needText = reason === 'OTHER' && !reasonText.trim()
  const canSave = Boolean(lines) && !error && reason && !needText

  const save = () =>
    edit.mutate(
      { suggestionId: suggestion.suggestionId, candidates: lines, reason, reasonText: reason === 'OTHER' ? reasonText.trim() : null },
      {
        onSuccess: (next) => {
          toast('수량을 고쳤어요. 금액을 다시 계산했어요', { tone: 'success' })
          onClose()
          onSaved(next)
        },
        onError: (e) => toast(e.message, { tone: 'error' }),
      },
    )

  return (
    <Sheet
      open
      onOpenChange={(open) => !open && onClose()}
      title="수량 고치기"
      description="금액은 고친 수량으로 다시 계산해요."
      footer={
        <>
          <Button variant="outline" onClick={onClose}>
            취소
          </Button>
          <ButtonLoading loading={edit.isPending} loadingText="고치고 있어요" disabled={!canSave} onClick={save}>
            저장
          </ButtonLoading>
        </>
      }
    >
      <div className="flex flex-col gap-4">
        {views.map((view) => {
          const id = `edit-qty-${view.id}`
          return (
            <div key={view.id} className="flex items-center gap-3">
              <label htmlFor={id} className="min-w-0 flex-1 text-label text-ink">
                <span className="block font-bold">{view.place}</span>
                <span className="block truncate text-caption text-ink-sub">{view.productName}</span>
              </label>
              <QuantityInput id={id} value={qty[view.id] ?? view.qty} onChange={(value) => setQty((prev) => ({ ...prev, [view.id]: value }))} min={1} unit={view.manual ? purchaseUnit : '개'} invalid={Boolean(error)} errorId="edit-qty-error" />
            </div>
          )
        })}
        <InlineError id="edit-qty-error">{error}</InlineError>
        <p className="text-label font-bold text-ink">고친 이유</p>
        <SheetRadioList name="edit-reason" options={EDIT_REASONS} value={reason} onChange={setReason} />
        {reason === 'OTHER' && (
          <label className="flex flex-col gap-2">
            <span className="text-caption text-ink-sub">이유를 적어 주세요</span>
            <input
              value={reasonText}
              onChange={(e) => setReasonText(e.target.value)}
              maxLength={400}
              className="h-11 w-full rounded-input bg-surface-muted px-3 text-label text-ink outline-none focus:ring-2 focus:ring-woori-blue"
            />
          </label>
        )}
      </div>
    </Sheet>
  )
}
