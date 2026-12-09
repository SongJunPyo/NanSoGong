import { useState } from 'react'
import { Link, useParams, useSearchParams } from 'react-router-dom'
import { Pencil } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Button, ButtonRow, Card, Eyebrow, H2, KV, P } from '@/components/common/ui'
import StockLevelBar from '@/features/inventory/components/StockLevelBar'
import ReorderBasisTip from '@/features/inventory/components/ReorderBasisTip'
import ReorderSettingSheet from '@/features/inventory/components/ReorderSettingSheet'
import OrderRequestSheet from '@/features/purchase/components/OrderRequestSheet'
import { useInventoryItem, useItemTransactions, usePurchaseSetting, useStockCounts, useStockSummary } from '@/features/inventory/queries'
import { orderMethodOf } from '@/features/inventory/orderMethod'
import { useOpenSuggestionByItem } from '@/features/purchase/suggestionQueries'
import {
  COUNT_TYPE_LABEL, ITEM_TYPE_LABEL, STOCK_STATUS, TXN_TYPE_LABEL, UNIT_LABEL, policyAction, statusHint,
  baseText, formatNumber, formatQty, formatStockTime, hasPack, itemQtyText, signedQty, stockQtyParts, thresholdText,
} from '@/features/inventory/display'
import { won } from '@/lib/format'

const SUB = 'text-[#4B5563]'

/**
 * 22 품목 상세 (UF-10 3 · UF-09 6) — 목록에서 뺀 숫자 · 최근 실사 · 장부 이력 · 실사 · 폐기 · 수정을 여기서
 *   입고 예정(incomingQty): 승인한 주문 대기 · 보낸 발주에서 아직 도착하지 않은 양. 있으면 남은 양 아래에 한 줄 + [발주 현황 보기]
 *   품목 정보(단가 · 포장)는 GET /{id}, 재고 숫자 · 상태 · 기준은 재고 현황 목록의 그 품목 줄 (#178 정할 것 8)
 *   입고분(소비기한)별 목록은 서버가 관리하지 않아서 최근 실사 + 장부 이력으로 대신한다 (#178 정할 것 4)
 */
export default function ItemDetailPage() {
  const { id } = useParams()
  const itemId = Number(id)
  const item = useInventoryItem(itemId)
  const stock = useStockSummary(itemId)
  // 기준 바꾸기 시트는 주소(?reorder=1)로도 연다: '하루 예상 사용량 넣기' 안내가 이 화면으로 보낸다
  const [searchParams, setSearchParams] = useSearchParams()
  const reorderOpen = searchParams.get('reorder') === '1'
  const [ordering, setOrdering] = useState(false) // [발주 추천 받기] 시트
  const openSuggestionId = useOpenSuggestionByItem().get(itemId) ?? null
  const setReorderOpen = (open) =>
    setSearchParams((prev) => {
      const next = new URLSearchParams(prev)
      if (open) next.set('reorder', '1')
      else next.delete('reorder')
      return next
    }, { replace: true })

  if (!Number.isInteger(itemId) || itemId <= 0 || item.isError) {
    return (
      <Screen title="품목">
        <p role="status" className="py-10 text-center text-label text-ink-sub">{item.error?.message ?? '품목을 찾을 수 없어요.'}</p>
      </Screen>
    )
  }
  if (item.isPending) {
    return (
      <Screen title="품목">
        <p role="status" className="py-10 text-center text-label text-ink-sub">품목을 불러오는 중이에요</p>
      </Screen>
    )
  }

  const data = item.data
  const row = stock.data
  const status = row?.status
  const notInitialized = status === 'NOT_INITIALIZED'

  return (
    <Screen
      title={data.name}
      headerActions={
        data.active ? (
          <Link
            to={`/inventory/items/${itemId}/edit`}
            aria-label="품목 수정"
            className="inline-flex size-10 items-center justify-center rounded-lg text-ink hover:bg-white/80"
          >
            <Pencil size={20} />
          </Link>
        ) : undefined
      }
    >
      {!data.active && (
        <p role="status" className="rounded-input bg-surface-muted px-4 py-3 text-label font-medium text-ink-sub">
          사용을 중지한 품목이에요. 기록만 볼 수 있어요.
        </p>
      )}

      <StockCard stock={stock} row={row} />

      {/* 상태에 맞는 행동만. 초기 재고가 없으면 실사 · 폐기를 할 수 없다 (서버 400) */}
      {data.active && notInitialized && (
        <Button to={`/inventory/items/${itemId}/initial-stock`}>초기 재고 입력</Button>
      )}
      {data.active && row && !notInitialized && (
        <ButtonRow>
          <Button variant={status === 'CHECK_NEEDED' ? 'primary' : 'outline'} to={`/inventory/adjust?item=${itemId}`}>
            실사 등록
          </Button>
          <Button variant="outline" to={`/inventory/adjust/discard?item=${itemId}`}>
            폐기 · 손실 등록
          </Button>
        </ButtonRow>
      )}
      {/* 발주 입구 (#584). 재고 부족 알림이 이 화면으로 보낸다 (구현-3-8). 열린 추천이 있으면 [추천 보기], 부족하면 [발주 추천 받기]
          부족할 때 진하게 강조하는 버튼은 이것 하나다. 주문으로 이어지는 결정은 추천안 화면(24-1)의 [승인] 하나 */}
      {data.active && openSuggestionId !== null && (
        <Button variant={status === 'SHORTAGE' ? 'primary' : 'outline'} to={`/orders/recommendation/${openSuggestionId}`}>
          추천 보기
        </Button>
      )}
      {data.active && openSuggestionId === null && status === 'SHORTAGE' && <Button onClick={() => setOrdering(true)}>발주 추천 받기</Button>}
      <OrderRequestSheet row={ordering ? row : null} onClose={() => setOrdering(false)} />

      {data.active && <SupplierCard itemId={itemId} itemName={data.name} />}

      <Card tone="line">
        <H2>품목 정보 · 운영 기준</H2>
        <KV label="종류 · 분류" value={[ITEM_TYPE_LABEL[data.itemType], data.category].filter(Boolean).join(' · ')} />
        <KV label="관리 단위" value={UNIT_LABEL[data.unit] ?? data.unit} />
        {hasPack(data) && <KV label="구매 단위" value={`1${data.purchaseUnit} = ${formatQty(data.packSize, data.unit)}`} />}
        <KV label="구매 단가" value={packPriceText(data)} />
        <KV label="관리 단위 단가" value={unitCostText(data)} />
        {row && (
          <KV
            label="발주 검토 기준"
            value={
              <span className="inline-flex items-center gap-1">
                {row.reorderMode === 'MANUAL' && <span className="rounded bg-woori-tint px-1.5 py-0.5 text-[11px] font-bold text-woori-deep">직접</span>}
                {thresholdText(row.reorderPoint, row.unit)}
                <ReorderBasisTip row={row} side="left" />
              </span>
            }
          />
        )}
        {row && <KV label="목표 확보 수량" value={thresholdText(row.targetQty, row.unit)} />}
        {data.active && row && (
          <Button variant="outline" onClick={() => setReorderOpen(true)}>
            발주 검토 기준 바꾸기
          </Button>
        )}
      </Card>
      {data.active && <ReorderSettingSheet open={reorderOpen} onOpenChange={setReorderOpen} itemId={itemId} />}

      <StockCountsCard itemId={itemId} unit={data.unit} />
      <TransactionsCard itemId={itemId} unit={data.unit} />
    </Screen>
  )
}

/**
 * 주로 사는 곳 (#584 · domain.md "거래처 · 품목 구매 설정" 10) — 주문 버튼이 아니라 설정 정보다
 *   거래처 이름 · 연락처 · 쇼핑몰 상품 · [바꾸기]. 전화 · 문자는 단골 가게 추천을 승인한 뒤 연락 시트에만 둔다 (#423):
 *   추천 없이 전화로 주문하면 기록이 안 남아 입고 예정에 들어가지 않고, 다음 날 같은 부족분이 또 추천된다
 */
function SupplierCard({ itemId, itemName }) {
  const setting = usePurchaseSetting(itemId)
  const editTo = `/inventory/items/${itemId}/edit`
  if (setting.isPending) return null
  const method = setting.isError ? null : orderMethodOf(setting.data, itemName)

  return (
    <Card tone="line">
      <div className="flex items-center justify-between gap-2">
        <H2>주로 사는 곳</H2>
        {method && (
          <Link to={editTo} className="inline-flex min-h-11 items-center rounded-lg px-2 text-label font-bold text-woori-deep hover:bg-woori-tint">
            {method.kind === 'none' ? '정하기' : '바꾸기'}
          </Link>
        )}
      </div>
      {setting.isError && <p className="text-label text-danger">{setting.error.message}</p>}
      {method?.kind === 'none' && <P>주로 사는 곳을 정해 두면 발주 추천이 그곳 기준으로 살 곳과 수량을 찾아요.</P>}
      {method?.kind === 'store' && (
        <>
          <KV label="단골 가게" value={method.name} />
          <KV label="연락처" value={method.phone ?? '없음'} />
        </>
      )}
      {(method?.kind === 'product' || method?.kind === 'search') && <KV label="쇼핑몰" value={method.shop} />}
      {method?.kind === 'product' && (
        <KV
          label="상품"
          value={
            <a href={method.url} target="_blank" rel="noopener noreferrer" className="text-woori-deep underline underline-offset-4">
              지정한 상품 보기
            </a>
          }
        />
      )}
      {method?.kind === 'search' && <KV label="찾는 이름" value={method.keyword || '—'} />}
      {method?.kind === 'store' && (
        <P small>
          전화 · 문자는 추천을 승인한 뒤 연락 화면에서 해요. 추천 없이 이미 전화로 주문했다면 [발주 추천 받기] → 승인 → [주문 결과 입력]으로 기록해야 입고 예정에 들어가요.
        </P>
      )}
    </Card>
  )
}

/** 구매 단가: '박스당 24,000원'. 없으면 '입력 전' */
function packPriceText(item) {
  if (item.packPrice === null || item.packPrice === undefined) return '입력 전'
  return `${hasPack(item) ? `${item.purchaseUnit}당 ` : ''}${won(Number(item.packPrice))}원`
}

/** 관리 단위 단가 (원가 계산 기준): '1개당 800원', 'g당 12.5원'. 없으면 '입력 전' */
function unitCostText(item) {
  if (item.unitCost === null || item.unitCost === undefined) return '입력 전'
  const unitLabel = UNIT_LABEL[item.unit] ?? ''
  return `${item.unit === 'EA' ? '1' : ''}${unitLabel}당 ${formatNumber(item.unitCost, 2)}원`
}

/** 지금 남은 양 — 서버 추정 재고 · 상태 · 계산 기준 */
function StockCard({ stock, row }) {
  if (stock.isError) {
    return (
      <Card>
        <Eyebrow>지금 남은 양</Eyebrow>
        <p className="text-label text-danger">{stock.error.message}</p>
      </Card>
    )
  }
  if (stock.isPending || !row) {
    return (
      <Card>
        <Eyebrow>지금 남은 양</Eyebrow>
        <p className={`text-label ${SUB}`}>{stock.isPending ? '재고를 불러오는 중이에요' : '재고 정보를 찾을 수 없어요.'}</p>
      </Card>
    )
  }
  const s = STOCK_STATUS[row.status]
  const parts = stockQtyParts(row)
  return (
    <Card>
      <div className="flex items-center gap-2">
        <Eyebrow>지금 남은 양 (추정)</Eyebrow>
        {s && (
          <span className={`ml-auto rounded-md px-2 py-1 text-[13px] leading-none font-bold ${s.badge}`}>
            <span aria-hidden="true">{s.mark}</span> {s.label}
          </span>
        )}
      </div>
      <p className="num text-[30px] font-bold text-ink">
        {parts ? parts.main : '수량 모름'}
        {parts?.sub && <span className={`ml-1.5 text-[16px] font-medium ${SUB}`}>{parts.sub}</span>}
      </p>
      {statusHint(row) && <p className="text-label text-ink-sub">{statusHint(row)}</p>}
      {policyAction(row) && (
        <div>
          <Button variant="text" to={policyAction(row).to}>{policyAction(row).label}</Button>
        </div>
      )}
      {Number(row.incomingQty) > 0 && (
        <div className="flex flex-wrap items-center gap-x-2">
          <p className="text-label text-ink">
            입고 예정 <span className="num font-bold">{itemQtyText(row.incomingQty, row)}</span>
            <span className={`ml-1 text-[13px] ${SUB}`}>(남은 양에는 아직 안 들어가 있어요)</span>
          </p>
          <Button variant="text" full={false} to="/orders">
            발주 현황 보기
          </Button>
        </div>
      )}
      <p className={`text-[13px] ${SUB}`}>
        {baseText(row)}
        {row.lastChangedAt && ` · 마지막 변동 ${formatStockTime(row.lastChangedAt)}`}
      </p>
      <StockLevelBar row={row} incomingLabel={false} />
    </Card>
  )
}

/** 이전 · 다음 쪽 (서버 페이지) */
function Pager({ page, data, onChange }) {
  if (!data || data.totalPages <= 1) return null
  return (
    <div className="flex items-center justify-between pt-1">
      <button type="button" disabled={page === 0} onClick={() => onChange(page - 1)}
        className="min-h-11 rounded-lg px-3 text-label font-medium text-woori-deep disabled:text-ink-mute">
        이전
      </button>
      <span className={`num text-caption ${SUB}`}>{page + 1} / {data.totalPages}</span>
      <button type="button" disabled={data.last} onClick={() => onChange(page + 1)}
        className="min-h-11 rounded-lg px-3 text-label font-medium text-woori-deep disabled:text-ink-mute">
        다음
      </button>
    </div>
  )
}

/** 최근 실사 (초기 재고 포함). 실사는 장부 추정과의 차이를 함께 보여 준다. 응답에 단위가 없어서 품목의 unit 을 받는다 */
function StockCountsCard({ itemId, unit }) {
  const [page, setPage] = useState(0)
  const counts = useStockCounts(itemId, page)
  const rows = counts.data?.content ?? []
  return (
    <Card tone="line">
      <H2>최근 실사</H2>
      {counts.isError ? (
        <p className="text-label text-danger">{counts.error.message}</p>
      ) : counts.isPending ? (
        <p className={`text-label ${SUB}`}>불러오는 중이에요</p>
      ) : rows.length === 0 ? (
        <p className={`text-label ${SUB}`}>아직 실사 기록이 없어요.</p>
      ) : (
        <ul className="flex flex-col divide-y divide-line">
          {rows.map((c) => {
            const diff = Number(c.difference)
            return (
              <li key={c.id} className="flex flex-col gap-0.5 py-2.5">
                <div className="flex items-center gap-2">
                  <span className="text-label font-medium text-ink">{COUNT_TYPE_LABEL[c.countType] ?? c.countType}</span>
                  <span className={`text-caption ${SUB}`}>{formatStockTime(c.countedAt)}</span>
                  <span className="num ml-auto text-label font-bold text-ink">{formatQty(c.countedQty, unit)}</span>
                </div>
                {c.countType === 'COUNT' && Number.isFinite(diff) && (
                  <p className={`num text-caption ${diff === 0 ? SUB : 'font-medium text-amber-800'}`}>
                    {diff === 0 ? '장부와 같아요' : `장부보다 ${signedQty(diff, unit)} (장부 ${formatQty(c.estimatedQty, unit)})`}
                  </p>
                )}
                {c.memo && <p className={`text-caption ${SUB}`}>{c.memo}</p>}
              </li>
            )
          })}
        </ul>
      )}
      <Pager page={page} data={counts.data} onChange={setPage} />
    </Card>
  )
}

/** 장부 이력 — 판매 · 취소 · 입고 · 폐기 · 손실 (최근 발생 순) */
function TransactionsCard({ itemId, unit }) {
  const [page, setPage] = useState(0)
  const txns = useItemTransactions(itemId, page)
  const rows = txns.data?.content ?? []
  return (
    <Card tone="line">
      <H2>재고 변동 기록</H2>
      {txns.isError ? (
        <p className="text-label text-danger">{txns.error.message}</p>
      ) : txns.isPending ? (
        <p className={`text-label ${SUB}`}>불러오는 중이에요</p>
      ) : rows.length === 0 ? (
        <p className={`text-label ${SUB}`}>아직 변동 기록이 없어요.</p>
      ) : (
        <ul className="flex flex-col divide-y divide-line">
          {rows.map((t) => (
            <li key={t.id} className="flex items-center gap-2 py-2.5">
              <span className="w-16 shrink-0 text-label font-medium text-ink">{TXN_TYPE_LABEL[t.txnType] ?? t.txnType}</span>
              <span className={`min-w-0 flex-1 truncate text-caption ${SUB}`}>
                {formatStockTime(t.occurredAt)}
                {t.memo && ` · ${t.memo}`}
              </span>
              <span className={`num shrink-0 text-label font-bold ${Number(t.qtyDelta) < 0 ? 'text-ink' : 'text-woori-deep'}`}>
                {signedQty(t.qtyDelta, unit)}
              </span>
            </li>
          ))}
        </ul>
      )}
      <Pager page={page} data={txns.data} onChange={setPage} />
    </Card>
  )
}

