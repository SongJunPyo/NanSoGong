import { useState } from 'react'
import { Button, P } from '@/components/common/ui'
import { Sheet } from '@/components/ui/sheet'
import { ButtonLoading } from '@/components/ui/loading'
import { QuantityInput } from '@/components/ui/quantity-input'
import { InlineError } from '@/components/ui/inline-error'
import { toast } from '@/components/ui/toast'
import { won } from '@/lib/format'
import { telHref } from '@/features/inventory/orderMethod'
import { manualResultBody, manualResultTotal, manualSmsText, smsHref } from '@/features/purchase/suggestionModel'
import { useRecordManualResult } from '@/features/purchase/suggestionQueries'

/**
 * 단골 가게 연락 시트 (#423): 승인 직후 · 주문 대기 카드에서 연다. 앱은 전화를 걸 수 없어 전화 · 문자 앱을 연다.
 *   전화 · 문자 앱을 연 것만으로 주문 완료로 보지 않는다. [주문했어요 · 결과 입력]으로 결과를 넣어야 주문이 된다
 *   [나중에 연락]: 같은 가게 품목을 더 승인한 뒤 주문 대기에서 한 번에 연락할 때
 *   연락처는 화면에만 쓴다 (서버 로그 · AI 로 보내지 않는다)
 * @param lines manualLines() 결과 [{ lineId, itemName, qty, purchaseUnit, unitPrice }]
 */
export function ManualContactSheet({ open, supplierName, contact, lines, onClose, onResult }) {
  const sms = manualSmsText(lines)
  return (
    <Sheet
      open={open}
      onOpenChange={(next) => !next && onClose()}
      title={`${supplierName}에 연락해 주문해 주세요`}
      description="통화나 문자로 주문한 뒤, 실제로 주문한 수량과 단가를 입력해 주세요."
      footer={
        <>
          <Button variant="outline" onClick={onClose}>
            나중에 연락
          </Button>
          <Button onClick={onResult}>주문했어요 · 결과 입력</Button>
        </>
      }
    >
      <div className="flex flex-col gap-3">
        <div className="rounded-input bg-surface-muted px-4 py-3">
          <p className="text-caption text-ink-sub">이번에 주문할 품목</p>
          <ul className="mt-1 flex flex-col gap-0.5">
            {lines.map((line) => (
              <li key={line.lineId} className="num text-label text-ink">
                {line.itemName} {line.qty.toLocaleString('ko-KR')}
                {line.purchaseUnit}
              </li>
            ))}
          </ul>
        </div>
        {contact ? (
          <>
            <p className="num text-label text-ink">{contact}</p>
            <div className="grid grid-cols-2 gap-2">
              <a
                href={telHref(contact)}
                className="inline-flex h-11 items-center justify-center rounded-button bg-woori-deep px-4 text-label font-bold text-white"
              >
                전화 걸기
              </a>
              <a
                href={smsHref(contact, sms)}
                className="inline-flex h-11 items-center justify-center rounded-button bg-surface-muted px-4 text-label font-bold text-ink"
              >
                문자 보내기
              </a>
            </div>
          </>
        ) : (
          <P>연락처가 없어요. 거래처 설정에서 전화번호를 넣으면 여기서 바로 전화 · 문자를 보낼 수 있어요.</P>
        )}
      </div>
    </Sheet>
  )
}

/**
 * 단골 가게 주문 결과 입력 (#423, POST …/manual-result): 줄마다 실제 수량 · 단가와 배송비.
 *   고치지 않은 줄은 승인 수량 · 예상 단가로 채워 둔다. 주문하지 않은 품목은 수량 0 (입고 예정에서 빠진다)
 *   금액은 서버가 다시 계산한다 (여기 합계는 미리보기)
 */
export function ManualResultSheet({ open, purchaseOrderId, supplierName, lines, onClose, onDone }) {
  const record = useRecordManualResult()
  const [inputs, setInputs] = useState({})
  const [shippingFee, setShippingFee] = useState('')
  const set = (lineId, key, value) => setInputs((prev) => ({ ...prev, [lineId]: { ...prev[lineId], [key]: value } }))

  let body = null
  let error = ''
  try {
    body = manualResultBody(lines, inputs, shippingFee)
  } catch (e) {
    error = e.message
  }
  const total = manualResultTotal(lines, inputs, shippingFee)

  const save = () =>
    record.mutate(
      { purchaseOrderId, ...body },
      {
        onSuccess: (order) => {
          toast(`${supplierName} 주문을 기록했어요. 입고되면 입고 확인해 주세요`, { tone: 'success' })
          onDone?.(order)
        },
        onError: (e) => toast(e.message, { tone: 'error' }),
      },
    )

  return (
    <Sheet
      open={open}
      onOpenChange={(next) => !next && onClose()}
      title="주문 결과 입력"
      description={`${supplierName}에 실제로 주문한 내용을 넣어 주세요. 주문하지 않은 품목은 수량 0이에요.`}
      footer={
        <>
          <Button variant="outline" onClick={onClose}>
            닫기
          </Button>
          <ButtonLoading loading={record.isPending} loadingText="기록하고 있어요" disabled={!body} onClick={save}>
            {total === null ? '저장' : `저장 · ${won(total)}원`}
          </ButtonLoading>
        </>
      }
    >
      <div className="flex flex-col gap-4">
        {lines.map((line) => {
          const input = inputs[line.lineId] ?? {}
          const qtyId = `manual-qty-${line.lineId}`
          const priceId = `manual-price-${line.lineId}`
          return (
            <div key={line.lineId} className="flex flex-col gap-2 rounded-input bg-surface-muted p-3">
              <p className="text-label font-bold text-ink">{line.itemName}</p>
              <div className="flex items-center gap-3">
                <label htmlFor={qtyId} className="w-12 shrink-0 text-caption text-ink-sub">
                  수량
                </label>
                <QuantityInput
                  id={qtyId}
                  value={input.qty ?? line.qty}
                  onChange={(value) => set(line.lineId, 'qty', value)}
                  min={0}
                  unit={line.purchaseUnit}
                  invalid={Boolean(error)}
                  errorId="manual-result-error"
                />
              </div>
              <div className="flex items-center gap-3">
                <label htmlFor={priceId} className="w-12 shrink-0 text-caption text-ink-sub">
                  단가
                </label>
                <input
                  id={priceId}
                  inputMode="numeric"
                  placeholder={line.unitPrice === null ? '산 적 없음 · 입력' : undefined}
                  value={input.unitPrice ?? line.unitPrice ?? ''}
                  onChange={(e) => {
                    const raw = e.target.value.replace(/[^\d]/g, '')
                    set(line.lineId, 'unitPrice', raw === '' ? '' : Number(raw))
                  }}
                  className="num h-11 min-w-0 flex-1 rounded-input bg-white px-3 text-label text-ink outline-none focus:ring-2 focus:ring-woori-blue"
                />
                <span className="shrink-0 text-caption text-ink-sub">원 / {line.purchaseUnit}</span>
              </div>
            </div>
          )
        })}
        <div className="flex items-center gap-3">
          <label htmlFor="manual-shipping" className="w-12 shrink-0 text-caption text-ink-sub">
            배송비
          </label>
          <input
            id="manual-shipping"
            inputMode="numeric"
            placeholder="없으면 비워 두세요"
            value={shippingFee}
            onChange={(e) => {
              const raw = e.target.value.replace(/[^\d]/g, '')
              setShippingFee(raw === '' ? '' : Number(raw))
            }}
            className="num h-11 min-w-0 flex-1 rounded-input bg-surface-muted px-3 text-label text-ink outline-none focus:ring-2 focus:ring-woori-blue"
          />
          <span className="shrink-0 text-caption text-ink-sub">원</span>
        </div>
        <InlineError id="manual-result-error">{error}</InlineError>
      </div>
    </Sheet>
  )
}
