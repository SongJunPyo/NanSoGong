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
import { orderMethodOf, telHref, withRo } from '@/features/inventory/orderMethod'
import {
  COUNT_TYPE_LABEL, ITEM_TYPE_LABEL, STOCK_STATUS, TXN_TYPE_LABEL, UNIT_LABEL, policyAction, statusHint,
  baseText, formatNumber, formatQty, formatStockTime, hasPack, signedQty, stockQtyParts, thresholdText,
} from '@/features/inventory/display'
import { won } from '@/lib/format'

const SUB = 'text-[#4B5563]'

/**
 * 22 품목 상세 (UF-10 3 · UF-09 6) — 목록에서 뺀 숫자 · 최근 실사 · 장부 이력 · 실사 · 폐기 · 수정을 여기서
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
  const [ordering, setOrdering] = useState(false) // [발주 신청] 시트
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
      {/* 재고 부족 알림이 이 화면으로 보낸다 (구현-3-8 알림 → 발주 추천). 재고 목록의 [발주 신청]과 같은 시트 */}
      {data.active && status === 'SHORTAGE' && <Button onClick={() => setOrdering(true)}>발주 신청</Button>}
      <OrderRequestSheet row={ordering ? row : null} onClose={() => setOrdering(false)} />

      {data.active && <OrderMethodCard itemId={itemId} itemName={data.name} shortage={status === 'SHORTAGE'} />}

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

const LINK_BTN = 'inline-flex h-[52px] w-full items-center justify-center rounded-button px-4 text-base font-bold transition active:scale-[.98]'

/**
 * 주문 방법 (#189 · domain.md "거래처 · 품목 구매 설정" 10) — 부족하면 위에 강조해서 보여 준다
 *   단골 가게 → 전화 걸기 / 쇼핑몰 → 상품 열기 또는 검색 열기 / 연동 거래처 → 앱 주문 (준비 중) / 없음 → 공급처 정하기
 *   쇼핑몰 검색은 검색 화면을 열 뿐이다. 용량을 환산해 가장 싼 상품을 고르는 것은 발주 추천(#162 P3)에서
 */
function OrderMethodCard({ itemId, itemName, shortage }) {
  const setting = usePurchaseSetting(itemId)
  const editTo = `/inventory/items/${itemId}/edit`
  if (setting.isPending) return null
  if (setting.isError) {
    return (
      <Card tone="line">
        <H2>주문 방법</H2>
        <p className="text-label text-danger">{setting.error.message}</p>
      </Card>
    )
  }
  const method = orderMethodOf(setting.data, itemName)
  // 부족할 때 대표 행동은 위의 [발주 신청]이라 여기 버튼은 늘 연한 색. 부족 표시는 카드 테두리와 문구로 남는다
  const primary = `${LINK_BTN} bg-woori-tint text-woori-deep`

  return (
    <Card tone={shortage ? 'amber' : 'line'}>
      <H2>주문 방법</H2>
      {shortage && <P tone="ink">재고가 부족해요. 이렇게 주문해 보세요.</P>}

      {method.kind === 'none' && (
        <>
          <P>주로 사는 곳을 정해 두면 부족할 때 주문 방법을 알려 드려요.</P>
          <Button variant="outline" to={editTo}>
            공급처 정하기
          </Button>
        </>
      )}

      {method.kind === 'store' && (
        <>
          <KV label="단골 가게" value={method.name} />
          {method.phone ? (
            <a href={telHref(method.phone)} className={primary}>
              전화하기 · {method.phone}
            </a>
          ) : (
            <>
              <P>전화번호가 없어요.</P>
              <Button variant="outline" to={editTo}>
                전화번호 추가
              </Button>
            </>
          )}
        </>
      )}

      {method.kind === 'api' && (
        <>
          <KV label="연동 거래처" value={method.name} />
          <P small>앱에서 바로 주문하는 기능은 준비 중이에요.</P>
        </>
      )}

      {method.kind === 'product' && (
        <>
          <KV label="쇼핑몰" value={method.shop} />
          <a href={method.url} target="_blank" rel="noopener noreferrer" className={primary}>
            {method.shop}에서 상품 열기
          </a>
        </>
      )}

      {method.kind === 'search' && (
        <>
          <KV label="쇼핑몰" value={method.shop} />
          {method.url ? (
            <>
              <a href={method.url} target="_blank" rel="noopener noreferrer" className={primary}>
                {method.shop}에서 '{method.keyword}' 찾기
              </a>
              <P small>
                {`'${method.keyword}'${withRo(method.keyword).slice(method.keyword.length)} 검색한 화면이 열려요. 용량을 비교해 가장 싼 상품을 골라 주는 기능은 발주 추천에서 준비 중이에요.`}
              </P>
            </>
          ) : (
            <P small>이 쇼핑몰은 검색 주소를 몰라요. 품목 수정에서 상품 주소를 넣어 주세요.</P>
          )}
        </>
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
      <p className={`text-[13px] ${SUB}`}>
        {baseText(row)}
        {row.lastChangedAt && ` · 마지막 변동 ${formatStockTime(row.lastChangedAt)}`}
      </p>
      <StockLevelBar row={row} />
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

