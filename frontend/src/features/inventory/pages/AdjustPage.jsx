import { useState } from 'react'
import { useNavigate, useSearchParams } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Card, Chips, H2, KV } from '@/components/common/ui'
import { InlineError } from '@/components/ui/inline-error'
import { ButtonLoading } from '@/components/ui/loading'
import { toast } from '@/components/ui/toast'
import StockQtyInput from '@/features/inventory/components/StockQtyInput'
import { DateTimeField, ItemPicker, MemoField } from '@/features/inventory/components/AdjustFields'
import { useInventoryItem, useRecordStockCount, useStockAt } from '@/features/inventory/queries'
import { formatQty, formatStockTime, localInputToIso, signedQty, toBaseQty, toLocalInputValue } from '@/features/inventory/display'

const QTY_ERROR_ID = 'adjust-qty-error'
const TIME_ERROR_ID = 'adjust-time-error'

// ⚠️ 가정 (#178 정할 것 10): 장부 추정과 절반 이상 차이 나면 '차이가 크다'고 본다. 저장은 막지 않고 한 번 더 확인만 부탁한다
const isBigGap = (diff, estimate) => estimate > 0 && Math.abs(diff) >= estimate * 0.5

/** 23 실사 등록 (UF-11 3A) — 실제로 센 수량을 그 시각의 기준점으로 저장한다. 이후 변동은 서버가 그 위에 더한다 */
export default function AdjustPage() {
  const navigate = useNavigate()
  const [params, setParams] = useSearchParams()
  const rawId = Number(params.get('item'))
  const itemId = Number.isInteger(rawId) && rawId > 0 ? rawId : null
  const item = useInventoryItem(itemId)
  const record = useRecordStockCount()

  const [at, setAt] = useState(() => toLocalInputValue())
  // 미래인지는 일시를 바꾸는 순간 계산한다 (렌더 중에 지금 시각을 읽지 않는다). 처음 값은 지금이라 미래가 아니다
  const [future, setFuture] = useState(false)
  const [qty, setQty] = useState({ packs: '', base: '' })
  const [memo, setMemo] = useState('')

  const atIso = localInputToIso(at)
  const changeAt = (value) => {
    const iso = localInputToIso(value)
    setAt(value)
    setFuture(iso !== null && new Date(iso).getTime() > Date.now())
  }
  const timeError = !atIso ? '실사 일시를 골라 주세요' : future ? '미래 시각은 고를 수 없어요' : ''
  const preview = useStockAt(itemId, atIso, { enabled: Boolean(atIso) && !future })

  const data = item.data
  const filled = qty.packs !== '' || qty.base !== ''
  const counted = data ? toBaseQty(qty, data.packSize) : null
  const qtyError = filled && counted === null ? '0 이상 숫자로 입력해 주세요' : ''
  const notInitialized = preview.data && !preview.data.initialized
  const estimate = preview.data?.initialized ? Number(preview.data.estimatedQty) : null
  const diff = filled && counted !== null && estimate !== null ? counted - estimate : null
  const gapWarning = diff !== null && isBigGap(diff, estimate)
    ? `장부 추정보다 ${formatQty(Math.abs(diff), data.unit)} ${diff < 0 ? '적어요' : '많아요'}. 한 번 더 세어 보고 저장해 주세요`
    : ''
  const canSave = Boolean(data?.active) && filled && counted !== null && !timeError && !notInitialized && !record.isPending

  const pick = (id) => setParams({ item: String(id) }, { replace: true })
  const linkFor = (type) => `/inventory/adjust/discard?${new URLSearchParams({ ...(itemId ? { item: String(itemId) } : {}), type })}`

  const save = () => {
    record.mutate(
      { itemId, countedQty: counted, countedAt: atIso, memo: memo.trim() || null },
      {
        onSuccess: () => {
          toast(`${data.name} 재고를 ${formatQty(counted, data.unit)}로 맞췄어요`)
          navigate(`/inventory/items/${itemId}`, { replace: true })
        },
        // 기준점 이전 시각(400) · 같은 시각 실사(409) · 초기 재고 없음(400)은 서버 문구 그대로. 입력은 그대로 둔다
        onError: (err) => toast(err.message, { tone: 'error' }),
      },
    )
  }

  return (
    <Screen title="재고 조정">
      <Chips items={['실사', '폐기', '손실']} links={[null, linkFor('DISPOSAL'), linkFor('LOSS')]} />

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

          {!data.active && <p role="alert" className="text-label text-danger">사용을 중지한 품목은 실사를 등록할 수 없어요.</p>}
          {notInitialized && (
            <p role="alert" className="text-label text-danger">이 시각에는 초기 재고가 없어요. 초기 재고를 먼저 입력하거나 그 뒤 시각을 골라 주세요.</p>
          )}

          <div className="flex flex-col gap-2">
            <label htmlFor="adjust-qty" className="text-[13px] font-medium text-ink-sub">
              실제로 센 수량
            </label>
            <StockQtyInput id="adjust-qty" item={data} value={qty} onChange={setQty} invalid={Boolean(qtyError)} errorId={QTY_ERROR_ID} />
            <InlineError id={QTY_ERROR_ID}>{qtyError || gapWarning}</InlineError>
          </div>

          <DateTimeField id="adjust-at" label="실사 일시" value={at} onChange={changeAt} error={timeError} errorId={TIME_ERROR_ID} />
          <MemoField value={memo} onChange={setMemo} />

          <Card tone="line">
            <H2>반영 결과</H2>
            <KV label="차이" value={diff === null ? '—' : diff === 0 ? '장부와 같아요' : signedQty(diff, data.unit)} tone={diff < 0 ? 'warn' : 'ink'} />
            <KV label="실사 시각 재고" value={filled && counted !== null ? formatQty(counted, data.unit) : '—'} tone="deep" />
            <p className="text-caption text-ink-sub">저장하면 이 시각 재고를 센 수량으로 맞추고, 그 뒤 판매 · 입고는 이어서 반영해요.</p>
          </Card>

          <ButtonLoading loading={record.isPending} loadingText="저장하고 있어요" disabled={!canSave} onClick={save}>
            저장
          </ButtonLoading>
        </>
      )}
    </Screen>
  )
}
