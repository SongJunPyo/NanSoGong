import { useRef, useState } from 'react'
import { useNavigate, useSearchParams } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Card, Chips, H2, KV, Label } from '@/components/common/ui'
import { InlineError } from '@/components/ui/inline-error'
import { ButtonLoading } from '@/components/ui/loading'
import { toast } from '@/components/ui/toast'
import StockQtyInput from '@/features/inventory/components/StockQtyInput'
import { DateTimeField, ItemPicker, MemoField } from '@/features/inventory/components/AdjustFields'
import { useInventoryItem, useRecordStockAdjustment, useStockAt } from '@/features/inventory/queries'
import { UNIT_LABEL, formatNumber, formatQty, formatStockTime, localInputToIso, toBaseQty, toLocalInputValue } from '@/features/inventory/display'
import { won } from '@/lib/format'
import { newId } from '@/utils/id'

const QTY_ERROR_ID = 'discard-qty-error'
const TIME_ERROR_ID = 'discard-time-error'
const TYPES = ['DISPOSAL', 'LOSS']
const TYPE_LABEL = { DISPOSAL: '폐기', LOSS: '손실' }
// 사유는 서버에 칸이 없어서 메모 앞에 붙여 보낸다 (예: '파손 · 박스째 떨어뜨림')
const REASONS = { DISPOSAL: ['소비기한 지남', '품질 이상', '기타'], LOSS: ['쏟음', '파손', '분실', '기타'] }

/** 23-1 폐기 · 손실 등록 (UF-11 3B) — 줄어든 양(관리 단위, 양수)을 장부에 기록한다 */
export default function DiscardPage() {
  const navigate = useNavigate()
  const [params, setParams] = useSearchParams()
  const rawId = Number(params.get('item'))
  const itemId = Number.isInteger(rawId) && rawId > 0 ? rawId : null
  const item = useInventoryItem(itemId)
  const record = useRecordStockAdjustment()

  const [type, setType] = useState(params.get('type') === 'LOSS' ? 'LOSS' : 'DISPOSAL')
  const [reason, setReason] = useState(0)
  const [at, setAt] = useState(() => toLocalInputValue())
  // 미래인지는 일시를 바꾸는 순간 계산한다 (렌더 중에 지금 시각을 읽지 않는다). 처음 값은 지금이라 미래가 아니다
  const [future, setFuture] = useState(false)
  const [qty, setQty] = useState({ packs: '', base: '' })
  const [memo, setMemo] = useState('')
  // 중복 저장 방지 키 (frontend.md): 저장을 누를 때 만들고, 같은 입력을 다시 보내면 같은 키, 입력이 바뀌거나 성공하면 새 키
  const keyRef = useRef(null)

  const atIso = localInputToIso(at)
  const changeAt = (value) => {
    const iso = localInputToIso(value)
    setAt(value)
    setFuture(iso !== null && new Date(iso).getTime() > Date.now())
  }
  const timeError = !atIso ? '발생 일시를 골라 주세요' : future ? '미래 시각은 고를 수 없어요' : ''
  const preview = useStockAt(itemId, atIso, { enabled: Boolean(atIso) && !future })

  const data = item.data
  const filled = qty.packs !== '' || qty.base !== ''
  const amount = data ? toBaseQty(qty, data.packSize) : null
  const qtyError = filled && (amount === null || amount <= 0) ? '0보다 큰 숫자로 입력해 주세요' : ''
  const notInitialized = preview.data && !preview.data.initialized
  const estimate = preview.data?.initialized ? Number(preview.data.estimatedQty) : null
  const valid = filled && amount !== null && amount > 0
  // 장부보다 많이 빼는 것은 막지 않는다 (장부가 틀렸을 수 있다). 대신 실사를 권한다
  const overWarning = valid && estimate !== null && amount > estimate
    ? `장부 추정(${formatQty(estimate, data.unit)})보다 많아요. 저장 뒤 실사로 수량을 맞춰 주세요`
    : ''
  const canSave = Boolean(data?.active) && valid && !timeError && !notInitialized && !record.isPending
  const reasonText = REASONS[type][reason] ?? REASONS[type][0]

  const pick = (id) => setParams({ item: String(id), type }, { replace: true })

  const save = () => {
    const body = { type, qty: amount, occurredAt: atIso, memo: [reasonText, memo.trim()].filter(Boolean).join(' · ').slice(0, 255) }
    const signature = JSON.stringify({ itemId, ...body })
    if (keyRef.current?.signature !== signature) keyRef.current = { signature, key: newId() }
    record.mutate(
      { itemId, ...body, idempotencyKey: keyRef.current.key },
      {
        onSuccess: () => {
          keyRef.current = null
          toast(`${TYPE_LABEL[type]} ${formatQty(amount, data.unit)}를 기록했어요`)
          navigate(`/inventory/items/${itemId}`, { replace: true })
        },
        // 실패하면 키를 남겨 둔다 → 같은 입력으로 다시 누르면 같은 키로 보내서 서버가 한 번만 기록한다
        onError: (err) => toast(err.message, { tone: 'error' }),
      },
    )
  }

  const lossCost = valid && data?.unitCost !== null && data?.unitCost !== undefined ? Math.round(amount * Number(data.unitCost)) : null

  return (
    <Screen title="재고 조정">
      <Chips
        key={type}
        items={['실사', '폐기', '손실']}
        defaultIndex={TYPES.indexOf(type) + 1}
        links={[`/inventory/adjust${itemId ? `?item=${itemId}` : ''}`, null, null]}
        onChange={(i) => {
          setType(TYPES[i - 1])
          setReason(0)
        }}
      />

      {!itemId && <ItemPicker value={itemId} onChange={pick} />}

      {itemId && item.isError && <p role="alert" className="text-label text-danger">{item.error.message}</p>}
      {itemId && item.isPending && <p role="status" className="text-label text-ink-sub">품목을 불러오는 중이에요</p>}

      {data && (
        <>
          <Card>
            <KV label="품목" value={data.name} />
            <KV
              label={atIso && !future ? `${formatStockTime(atIso)} 장부 추정` : '장부 추정'}
              value={preview.isError ? '확인 못 함' : estimate !== null ? formatQty(estimate, data.unit) : notInitialized ? '초기 재고 없음' : '—'}
            />
            {preview.isError && <p className="text-caption text-danger">{preview.error.message}</p>}
          </Card>

          {!data.active && <p role="alert" className="text-label text-danger">사용을 중지한 품목은 {TYPE_LABEL[type]}을 등록할 수 없어요.</p>}
          {notInitialized && (
            <p role="alert" className="text-label text-danger">이 시각에는 초기 재고가 없어요. 초기 재고를 먼저 입력하거나 그 뒤 시각을 골라 주세요.</p>
          )}

          <div className="flex flex-col gap-2">
            <label htmlFor="discard-qty" className="text-[13px] font-medium text-ink-sub">
              {TYPE_LABEL[type]}한 양
            </label>
            <StockQtyInput id="discard-qty" item={data} value={qty} onChange={setQty} invalid={Boolean(qtyError)} errorId={QTY_ERROR_ID} />
            <InlineError id={QTY_ERROR_ID}>{qtyError || overWarning}</InlineError>
          </div>

          <DateTimeField id="discard-at" label="발생 일시" value={at} onChange={changeAt} error={timeError} errorId={TIME_ERROR_ID} />

          <div className="flex flex-col gap-2">
            <Label>사유</Label>
            <Chips key={type} items={REASONS[type]} onChange={setReason} />
          </div>
          <MemoField value={memo} onChange={setMemo} placeholder="예: 박스째 떨어뜨림" />

          <Card tone="line">
            <H2>반영 결과</H2>
            <KV label="변동" value={valid ? `−${formatQty(amount, data.unit)} (${TYPE_LABEL[type]})` : '—'} tone="warn" />
            <KV label="저장 후 장부 추정" value={valid && estimate !== null ? formatQty(estimate - amount, data.unit) : '—'} tone="deep" />
            <KV label="원가 손실 (지금 단가)" value={lossCost !== null ? `약 ${won(lossCost)}원` : '—'} tone="sub" />
            {valid && data.unitCost !== null && (
              <p className="text-caption text-ink-sub">
                {data.unit === 'EA' ? '1' : ''}{UNIT_LABEL[data.unit]}당 {formatNumber(data.unitCost, 2)}원으로 계산했어요. 장부에는 발생 시점 단가로 기록돼요.
              </p>
            )}
          </Card>

          <ButtonLoading loading={record.isPending} loadingText="저장하고 있어요" disabled={!canSave} onClick={save}>
            저장
          </ButtonLoading>
        </>
      )}
    </Screen>
  )
}
