import { useState } from 'react'
import { useNavigate, useParams } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Button, Card, KV, P } from '@/components/common/ui'
import { InlineError } from '@/components/ui/inline-error'
import { ButtonLoading } from '@/components/ui/loading'
import { toast } from '@/components/ui/toast'
import StockQtyInput from '@/features/inventory/components/StockQtyInput'
import { DateTimeField, MemoField } from '@/features/inventory/components/AdjustFields'
import { useInventoryItem, useSetInitialStock, useStockSummary } from '@/features/inventory/queries'
import { formatQty, hasPack, localInputToIso, toBaseQty, toLocalInputValue, UNIT_LABEL } from '@/features/inventory/display'

const QTY_ERROR_ID = 'initial-qty-error'
const TIME_ERROR_ID = 'initial-time-error'

/**
 * 22-1 초기 재고 입력 (UF-09 3) — 품목의 첫 기준점. 이 수량 위에 판매 · 입고 · 폐기를 더해 추정 재고를 계산한다
 *   품목당 한 번만 (다시 넣으면 409). 이후 수량을 고칠 때는 실사(23)로 한다
 *   들어오는 길: 품목 등록 직후 · 품목 상세 · 재고 목록의 '초기 재고 입력' (상태가 NOT_INITIALIZED 일 때)
 *   온보딩 05(/onboarding/stock, 여러 품목 한꺼번에)는 이번 범위 밖 (#178)
 */
export default function ItemInitialStockPage() {
  const navigate = useNavigate()
  const { id } = useParams()
  const itemId = Number(id)
  const validId = Number.isInteger(itemId) && itemId > 0
  const item = useInventoryItem(validId ? itemId : null)
  const stock = useStockSummary(validId ? itemId : null)
  const save = useSetInitialStock()

  const [qty, setQty] = useState({ packs: '', base: '' })
  const [at, setAt] = useState(() => toLocalInputValue())
  // 미래인지는 일시를 바꾸는 순간 계산한다 (렌더 중에 지금 시각을 읽지 않는다)
  const [future, setFuture] = useState(false)
  const [memo, setMemo] = useState('')
  // 저장했더니 409 — 다른 기기에서 먼저 넣은 경우. 목록이 아직 옛 상태여도 안내를 보여 준다
  const [conflict, setConflict] = useState(false)

  if (!validId || item.isError) {
    return (
      <Screen title="초기 재고 입력">
        <p role="status" className="py-10 text-center text-label text-ink-sub">{item.error?.message ?? '품목을 찾을 수 없어요.'}</p>
      </Screen>
    )
  }
  if (item.isPending || stock.isPending) {
    return (
      <Screen title="초기 재고 입력">
        <p role="status" className="py-10 text-center text-label text-ink-sub">품목을 불러오는 중이에요</p>
      </Screen>
    )
  }

  const data = item.data
  const already = conflict || (stock.data && stock.data.status !== 'NOT_INITIALIZED')

  if (!data.active) {
    return (
      <Screen title="초기 재고 입력">
        <Card>
          <KV label="품목" value={data.name} />
          <P small>사용을 중지한 품목에는 초기 재고를 입력할 수 없어요.</P>
        </Card>
        <Button variant="outline" to={`/inventory/items/${itemId}`}>
          품목 상세로
        </Button>
      </Screen>
    )
  }

  if (already) {
    return (
      <Screen title="초기 재고 입력">
        <Card>
          <KV label="품목" value={data.name} />
          <p role="status" className="text-label font-medium text-ink">
            이미 초기 재고를 입력했어요. 수량을 고치려면 실사를 등록해 주세요.
          </p>
        </Card>
        <Button to={`/inventory/adjust?item=${itemId}`}>
          실사 등록하러 가기
        </Button>
      </Screen>
    )
  }

  const atIso = localInputToIso(at)
  const changeAt = (value) => {
    const iso = localInputToIso(value)
    setAt(value)
    setFuture(iso !== null && new Date(iso).getTime() > Date.now())
  }
  const timeError = !atIso ? '기준 일시를 골라 주세요' : future ? '미래 시각은 고를 수 없어요' : ''
  const filled = qty.packs !== '' || qty.base !== ''
  const counted = toBaseQty(qty, data.packSize)
  const qtyError = filled && counted === null ? '0 이상 숫자로 입력해 주세요' : ''
  const canSave = filled && counted !== null && !timeError && !save.isPending

  const submit = () => {
    save.mutate(
      { itemId, countedQty: counted, countedAt: atIso, memo: memo.trim() || null },
      {
        onSuccess: () => {
          toast(`${data.name} 초기 재고를 ${formatQty(counted, data.unit)}로 저장했어요`)
          navigate(`/inventory/items/${itemId}`, { replace: true })
        },
        onError: (err) => {
          if (err.status === 409) setConflict(true)
          else toast(err.message, { tone: 'error' }) // 미래 시각 · 사용 중지 품목(400)은 서버 문구 그대로. 입력은 그대로 둔다
        },
      },
    )
  }

  return (
    <Screen title="초기 재고 입력">
      <Card>
        <KV label="품목" value={data.name} />
        <KV label="관리 단위" value={UNIT_LABEL[data.unit] ?? data.unit} />
        {hasPack(data) && <KV label="구매 단위" value={`1${data.purchaseUnit} = ${formatQty(data.packSize, data.unit)}`} />}
        <P small>지금 매장에 있는 양을 세어 입력해 주세요. 이 수량부터 판매 · 입고를 이어서 계산해요. 품목마다 한 번만 입력해요.</P>
      </Card>

      <div className="flex flex-col gap-2">
        <label htmlFor="initial-qty" className="text-[13px] font-medium text-ink-sub">
          지금 있는 양
        </label>
        <StockQtyInput id="initial-qty" item={data} value={qty} onChange={setQty} invalid={Boolean(qtyError)} errorId={QTY_ERROR_ID} />
        <InlineError id={QTY_ERROR_ID}>{qtyError}</InlineError>
      </div>

      <DateTimeField id="initial-at" label="기준 일시 (센 시각)" value={at} onChange={changeAt} error={timeError} errorId={TIME_ERROR_ID} />
      <MemoField value={memo} onChange={setMemo} placeholder="예: 영업 시작 전 셈" />

      <ButtonLoading loading={save.isPending} loadingText="저장하고 있어요" disabled={!canSave} onClick={submit}>
        저장
      </ButtonLoading>
    </Screen>
  )
}
