import { useRef, useState } from 'react'
import { useLocation, useNavigate } from 'react-router-dom'
import { LayoutList, PackageCheck, PackageX } from 'lucide-react'
import { Sheet } from '@/components/ui/sheet'
import { won } from '@/lib/format'
import { formatNumber, orderEstimate, shortageSummaryText, stockQtyParts } from '@/features/inventory/display'
import { supplierKind } from '@/features/inventory/orderMethod'
import { useInventoryItemsById, usePurchaseNeeds } from '@/features/inventory/queries'

const KIND_LABEL = { store: '오프라인', online: '온라인', api: '연동' }
// AI 도우미 'AI 발주 추천 목록'이 /inventory#shortage-overview 로 보낸다 → 한눈에 보기를 바로 연다 (assistantModel.js)
const ANCHOR = 'shortage-overview'

/**
 * 재고 관리 제목 아래 한 줄 요약 (금융 탭 기간 선택 아래 한 줄 요약과 같은 모양) + [한눈에 보기]
 *   한눈에 보기: 부족 품목마다 지금 재고 · 발주처 · 단가 · 추천 수량 · 예상 금액을 한 팝업에. 맨 아래 예상 지출 합계
 *   추천 수량 · 발주처: 발주 필요량 API (domain.md 발주 필요량). 단가: 품목 구매 단가(1 구매 단위). 예상 금액은 주요 거래처 · 단가가 있을 때만
 * @param rows 재고 현황 중 부족(SHORTAGE) 품목
 */
export default function ShortageOverview({ rows }) {
  const location = useLocation()
  const navigate = useNavigate()
  const [open, setOpen] = useState(false)
  const trigger = useRef(null)
  const Icon = rows.length ? PackageX : PackageCheck
  const fromAssistant = location.hash === `#${ANCHOR}` && rows.length > 0
  const close = () => {
    setOpen(false)
    // 주소의 #shortage-overview 를 지운다: 닫은 뒤 새로 그리거나 돌아와도 다시 열리지 않게
    if (fromAssistant) navigate({ pathname: location.pathname, search: location.search }, { replace: true })
    requestAnimationFrame(() => trigger.current?.focus({ preventScroll: true }))
  }

  return (
    <>
      <div id={ANCHOR} className="flex items-center gap-2 rounded-card bg-woori-tint px-3 py-3 sm:gap-3 sm:px-5">
        <Icon size={20} aria-hidden="true" className={`shrink-0 ${rows.length ? 'text-danger' : 'text-woori-blue'}`} />
        <p className="flex min-h-[2lh] min-w-0 flex-1 items-center text-[13px] leading-relaxed font-bold text-ink sm:text-label">
          {shortageSummaryText(rows)}
        </p>
        {rows.length > 0 && (
          <button
            ref={trigger}
            type="button"
            onClick={() => setOpen(true)}
            className="assistant-action ml-auto inline-flex min-h-8 shrink-0 cursor-pointer items-center gap-1 rounded-lg bg-white px-2 text-[11px] font-bold whitespace-nowrap text-woori-deep shadow-sm transition hover:bg-woori-deep hover:text-white focus-visible:outline-2 focus-visible:outline-woori-blue active:scale-[0.98] sm:px-2.5 sm:text-caption"
          >
            <LayoutList size={13} aria-hidden="true" />
            한눈에 보기
          </button>
        )}
      </div>
      {(open || fromAssistant) && <OverviewSheet rows={rows} onClose={close} />}
    </>
  )
}

function OverviewSheet({ rows, onClose }) {
  const needs = usePurchaseNeeds()
  const items = useInventoryItemsById(rows.map((row) => row.itemId))
  const needOf = (itemId) => needs.data?.find((need) => need.itemId === itemId) ?? null
  const lines = rows.map((row) => {
    const need = needOf(row.itemId)
    const item = items[row.itemId]
    const price = item?.data?.packPrice ?? null
    return { row, need, item, price, total: need ? orderEstimate(need, price) : null }
  })
  const counted = lines.filter((line) => line.total !== null)
  const sum = counted.reduce((acc, line) => acc + line.total, 0)
  const loading = needs.isPending || lines.some((line) => line.item?.isPending)

  return (
    <Sheet
      open
      onOpenChange={(next) => !next && onClose()}
      title={`부족한 재고 ${rows.length}개`}
      description="지금 재고와 주요 거래처 단가로 추천 수량만큼 시킬 때의 금액이에요."
      footer={
        <div className="flex flex-col gap-1 border-t border-line pt-3">
          <div className="flex items-baseline gap-3">
            <span className="text-label font-bold text-ink">예상 지출 합계</span>
            <span className="num ml-auto text-h2 font-bold text-woori-deep">{loading ? '계산 중' : `${won(sum)}원`}</span>
          </div>
          {!loading && (
            <p className="text-right text-caption text-ink-sub">
              {counted.length === rows.length ? `${rows.length}개 품목 · 배송비 빼고` : `계산한 ${counted.length}개 품목만 · 배송비 빼고`}
            </p>
          )}
        </div>
      }
    >
      {needs.isError && <p role="alert" className="mb-3 text-label text-danger">발주처 · 추천 수량을 불러오지 못했어요. {needs.error.message}</p>}
      <ul className="flex flex-col gap-3 pb-2">
        {lines.map((line) => (
          <li key={line.row.itemId}>
            <OverviewItem {...line} needsLoading={needs.isPending} />
          </li>
        ))}
      </ul>
    </Sheet>
  )
}

function OverviewItem({ row, need, item, price, total, needsLoading }) {
  const qty = stockQtyParts(row)
  const unit = need?.purchaseUnit ?? row.purchaseUnit ?? item?.data?.purchaseUnit ?? ''
  const supplier = need?.supplierId ? need.supplierName : null
  const kind = supplier ? KIND_LABEL[supplierKind({ name: supplier, orderChannel: need.orderChannel })] : null
  const orderQty = need?.orderQty === null || need?.orderQty === undefined ? null : Number(need.orderQty)

  // 0 은 입고 예정으로 채워질 때(COVERED_BY_INCOMING)만 '입고 예정으로 충분'. 그 밖의 0 은 목표만큼 이미 있다는 뜻
  const zeroText = need?.reasons?.includes('COVERED_BY_INCOMING') ? '입고 예정으로 충분' : '추가 주문 필요 없음'
  const orderText = needsLoading ? '불러오는 중' : orderQty === null ? '계산 전' : orderQty <= 0 ? zeroText : `${formatNumber(orderQty, 1)}${unit}`
  const priceText = item?.isPending ? '불러오는 중' : price === null ? null : `${won(price)}원 / 1${unit}`
  const totalText = total !== null ? `${won(total)}원` : !supplier ? '주요 거래처를 정하면 계산해요' : price === null ? '단가를 넣으면 계산해요' : '—'

  return (
    <section aria-label={row.name} className="flex flex-col gap-2 rounded-input bg-surface-muted p-4">
      <h3 className="text-body font-bold text-ink">{row.name}</h3>
      <dl className="flex flex-col gap-1.5 text-label">
        <Row label="지금 재고" value={qty ? `${qty.main}${qty.sub ? ` (${qty.sub})` : ''}` : '수량 모름'} />
        <Row label="발주처" value={supplier ? `${supplier} · ${kind}` : needsLoading ? '불러오는 중' : null} empty="주요 거래처 없음" />
        <Row label="단가" value={priceText} empty="구매 단가 없음" />
        <Row label="추천 수량" value={orderText} />
        <div className="mt-1 flex items-baseline gap-3 border-t border-line pt-2">
          <dt className="font-bold text-ink">예상 금액</dt>
          <dd className={`num ml-auto text-right font-bold ${total !== null ? 'text-woori-deep' : 'text-caption text-ink-sub'}`}>{totalText}</dd>
        </div>
      </dl>
    </section>
  )
}

function Row({ label, value, empty }) {
  return (
    <div className="flex items-baseline gap-3">
      <dt className="shrink-0 text-ink-sub">{label}</dt>
      <dd className={`num ml-auto min-w-0 truncate text-right font-bold ${value ? 'text-ink' : 'text-ink-mute'}`}>{value ?? empty}</dd>
    </div>
  )
}
