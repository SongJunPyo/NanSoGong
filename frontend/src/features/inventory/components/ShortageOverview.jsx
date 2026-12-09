import { useRef, useState } from 'react'
import { useLocation, useNavigate } from 'react-router-dom'
import { PackageCheck, PackageX, Sparkles } from 'lucide-react'
import { Sheet } from '@/components/ui/sheet'
import { won } from '@/lib/format'
import { ButtonLoading } from '@/components/ui/loading'
import { toast } from '@/components/ui/toast'
import { formatNumber, isOrderableLine, orderEstimate, shortageSummaryText, stockQtyParts, supplierTabs } from '@/features/inventory/display'
import { supplierKind } from '@/features/inventory/orderMethod'
import { useInventoryItemsById, usePurchaseNeeds, useSuppliers } from '@/features/inventory/queries'
import { skipText, startOutcome } from '@/features/purchase/suggestionModel'
import { useStartSuggestion } from '@/features/purchase/suggestionQueries'

const KIND_LABEL = { store: '오프라인', online: '온라인', api: '연동' }
// AI 도우미 'AI 발주 추천 목록'이 /inventory#shortage-overview 로 보낸다 → AI 발주 추천 팝업을 바로 연다 (assistantModel.js)
const ANCHOR = 'shortage-overview'

/**
 * 재고 관리 제목 아래 한 줄 요약 (금융 탭 기간 선택 아래 한 줄 요약과 같은 모양) + [AI 발주 추천]
 *   AI 발주 추천: 위에 등록한 공급처 탭, 가운데 그 공급처가 주요 거래처인 부족 품목(체크박스), 아래 체크한 품목의 예상 금액 + [주문하기].
 *     품목마다 지금 재고 · 단가 · 추천 수량 · 예상 금액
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
      <div id={ANCHOR} tabIndex={-1} className="assistant-guidance-area flex items-center gap-2 rounded-card bg-woori-tint px-3 py-3 outline-none sm:gap-3 sm:px-5">
        <Icon size={20} aria-hidden="true" className={`shrink-0 ${rows.length ? 'text-danger' : 'text-woori-blue'}`} />
        <p className="flex min-h-[2lh] min-w-0 flex-1 items-center text-[13px] leading-relaxed font-bold text-ink sm:text-label">
          {shortageSummaryText(rows)}
        </p>
        {rows.length > 0 && (
          <button
            ref={trigger}
            type="button"
            onClick={() => setOpen(true)}
            className="ml-auto inline-flex min-h-8 shrink-0 cursor-pointer items-center gap-1 rounded-lg bg-white px-2 text-[11px] font-bold whitespace-nowrap text-woori-deep shadow-sm transition hover:bg-woori-deep hover:text-white focus-visible:outline-2 focus-visible:outline-woori-blue active:scale-[0.98] sm:px-2.5 sm:text-caption"
          >
            <Sparkles size={13} aria-hidden="true" />
            AI 발주 추천
          </button>
        )}
      </div>
      {(open || fromAssistant) && <OverviewSheet rows={rows} onClose={close} />}
    </>
  )
}

/** [주문하기] 위 안내: 고른 탭의 주문 방식(거래처 orderChannel)에 맞춘다. 승인 뒤 흐름은 서버와 같다 */
function orderHint(tab) {
  if (!tab?.supplierId) return '주요 거래처를 정해야 주문할 수 있어요. 품목 수정에서 정해 주세요.'
  if (tab.orderChannel === 'BROWSER') return '승인하면 주문 대기에 모이고, [주문서 만들기]로 한 번에 주문해요. 배송비 빼고'
  if (tab.orderChannel === 'API') return '승인하면 연동된 거래처에 바로 주문을 보내요. 배송비 빼고'
  return '승인하면 주문 대기에 모이고, 가게에 연락해 한 번에 주문해요. 배송비 빼고'
}

// 발주 신청 API(POST …/suggestion-jobs)가 한 번에 받는 품목 수 (PurchaseSuggestStartRequest @Size(max = 20))
const MAX_ORDER_ITEMS = 20

/**
 * 공급처 탭 → 그 공급처가 주요 거래처인 부족 품목 → 체크한 품목만 [주문하기].
 *   체크는 화면에만 둔다 (저장하지 않음). 처음엔 주문할 수 있는 품목(주요 거래처 + 추천 수량 0 초과)을 모두 체크한다
 *   [주문하기] = 체크한 품목으로 발주 신청 (품목마다 AI 발주 제안). 승인하면 그 공급처의 주문 대기에 모여 [주문서 만들기] · [연락하기]로 한 번에 주문한다
 *     품목 하나만 맡겼으면 그 제안 · AI 작업 화면으로, 여러 개면 발주 제안 목록으로 간다. 다 건너뛰었으면 이 팝업에 사유를 보여 준다
 */
function OverviewSheet({ rows, onClose }) {
  const navigate = useNavigate()
  const needs = usePurchaseNeeds()
  const suppliers = useSuppliers()
  const items = useInventoryItemsById(rows.map((row) => row.itemId))
  const start = useStartSuggestion()
  const [picked, setPicked] = useState(null)              // 고른 공급처 탭 key (null = 맨 앞)
  const [unchecked, setUnchecked] = useState(() => new Set()) // 체크를 푼 품목 번호
  const [skipped, setSkipped] = useState(null)            // [주문하기]에서 모두 건너뛴 품목 [{ line, next }]

  const needOf = (itemId) => needs.data?.find((need) => need.itemId === itemId) ?? null
  const lines = rows.map((row) => {
    const need = needOf(row.itemId)
    const item = items[row.itemId]
    const price = item?.data?.packPrice ?? null
    return { row, need, item, price, total: need ? orderEstimate(need, price) : null, supplierId: need?.supplierId ?? null, supplierName: need?.supplierName ?? null }
  })
  const tabs = supplierTabs(lines, suppliers.data ?? [])
  const tab = tabs.find((t) => t.key === picked) ?? tabs[0] ?? null
  const orderable = (tab?.lines ?? []).filter(isOrderableLine)
  const chosen = orderable.filter((line) => !unchecked.has(line.row.itemId))
  const counted = chosen.filter((line) => line.total !== null)
  const sum = counted.reduce((acc, line) => acc + line.total, 0)
  const listing = needs.isPending || suppliers.isPending
  const pricing = listing || chosen.some((line) => line.item?.isPending)

  const pickTab = (key) => {
    setPicked(key)
    setSkipped(null)
  }
  const toggle = (itemId) => {
    setSkipped(null)
    setUnchecked((prev) => {
      const next = new Set(prev)
      if (next.has(itemId)) next.delete(itemId)
      else next.add(itemId)
      return next
    })
  }
  const toggleAll = () => {
    setSkipped(null)
    setUnchecked((prev) => {
      const next = new Set(prev)
      const allOn = chosen.length === orderable.length
      for (const line of orderable) allOn ? next.add(line.row.itemId) : next.delete(line.row.itemId)
      return next
    })
  }

  const order = () => {
    const target = chosen
    start.mutate(target.map((line) => line.row.itemId), {
      onSuccess: (data) => {
        const outcomes = target.map((line) => ({ line, next: startOutcome(data, line.row.itemId) }))
        const begun = outcomes.filter(({ next }) => next.kind === 'suggestion' || next.kind === 'job')
        const missed = outcomes.filter(({ next }) => next.kind !== 'suggestion' && next.kind !== 'job')
        if (begun.length === 0) {
          setSkipped(missed)
          return
        }
        onClose()
        const [only] = begun
        if (begun.length === 1 && missed.length === 0) {
          navigate(only.next.kind === 'suggestion'
            ? `/orders/recommendation/${only.next.suggestionId}`
            : `/orders/recommendation/jobs/${only.next.jobId}?item=${encodeURIComponent(only.line.row.name)}`)
          return
        }
        navigate('/orders/recommendation')
        const searching = begun.some(({ next }) => next.kind === 'job')
        toast(
          `${tab.supplierName} ${begun.length}개 품목을 발주 제안으로 보냈어요.${missed.length ? ` ${missed.length}개는 주문할 수 없어 뺐어요.` : ''}${searching ? ' AI가 살 곳을 다 찾으면 알려 드릴게요.' : ''}`,
          { tone: 'info' },
        )
      },
    })
  }

  return (
    <Sheet
      open
      onOpenChange={(next) => !next && onClose()}
      title="AI 발주 추천"
      description={`부족한 재고 ${rows.length}개를 공급처별로 나눴어요. 공급처를 고르고 주문할 품목을 체크해 주세요.`}
      footer={
        <div className="flex flex-col gap-2 border-t border-line pt-3">
          <div className="flex items-baseline gap-3">
            <span className="text-label font-bold text-ink">선택한 {chosen.length}개 예상 금액</span>
            <span className="num ml-auto text-h2 font-bold text-woori-deep">
              {pricing ? '계산 중' : `${won(sum)}원${counted.length < chosen.length ? '+' : ''}`}
            </span>
          </div>
          <p className="text-caption text-ink-sub">
            {chosen.length > MAX_ORDER_ITEMS
              ? `한 번에 ${MAX_ORDER_ITEMS}개까지 주문할 수 있어요. 체크를 조금 풀어 주세요.`
              : orderHint(tab)}
          </p>
          <ButtonLoading
            loading={start.isPending}
            loadingText="발주 제안을 준비하고 있어요"
            disabled={listing || !tab?.supplierId || chosen.length === 0 || chosen.length > MAX_ORDER_ITEMS}
            onClick={order}
          >
            {tab?.supplierId && chosen.length > 0 ? `${tab.supplierName}에서 ${chosen.length}개 주문하기` : '주문하기'}
          </ButtonLoading>
        </div>
      }
    >
      {needs.isError && <p role="alert" className="mb-3 text-label text-danger">발주처 · 추천 수량을 불러오지 못했어요. {needs.error.message}</p>}
      {listing ? (
        <p role="status" className="py-6 text-center text-label text-ink-sub">공급처별로 나누는 중이에요</p>
      ) : (
        <div className="flex flex-col gap-3 pb-2">
          <div role="group" aria-label="공급처" className="sticky top-0 z-10 -mx-1 flex gap-1.5 overflow-x-auto bg-white px-1 pt-1 pb-2">
            {tabs.map((t) => {
              const active = t.key === tab?.key
              return (
                <button
                  key={t.key}
                  type="button"
                  aria-pressed={active}
                  onClick={() => pickTab(t.key)}
                  className={`inline-flex min-h-9 shrink-0 cursor-pointer items-center gap-1 rounded-full px-3 text-caption font-bold whitespace-nowrap transition focus-visible:outline-2 focus-visible:outline-woori-blue ${active ? 'bg-woori-deep text-white' : t.lines.length ? 'bg-woori-tint text-woori-deep hover:bg-woori-deep/10' : 'bg-surface-muted text-ink-mute hover:text-ink-sub'}`}
                >
                  {t.supplierName ?? '주요 거래처 없음'}
                  <span className={`num ${active ? 'text-white/80' : ''}`}>{t.lines.length}</span>
                </button>
              )
            })}
          </div>
          {tab && <SupplierList tab={tab} orderable={orderable} chosen={chosen} unchecked={unchecked} onToggle={toggle} onToggleAll={toggleAll} />}
          {skipped && (
            <div role="alert" className="flex flex-col gap-1.5 rounded-input bg-danger-bg p-3 text-label">
              <p className="font-bold text-danger">고른 품목은 지금 주문할 수 없어요</p>
              {skipped.map(({ line, next }) => (
                <p key={line.row.itemId} className="text-ink">
                  <b>{line.row.name}</b> · {next.kind === 'skipped' ? skipText(next.reason, next.needReasons) : '결과를 확인하지 못했어요. 잠시 뒤 다시 눌러 주세요.'}
                </p>
              ))}
            </div>
          )}
          {start.isError && <p role="alert" className="text-label text-danger">{start.error.message}</p>}
        </div>
      )}
    </Sheet>
  )
}

/** 고른 공급처의 부족 품목: 주문 방식 · 개수 · [전체 선택] + 체크박스 품목 카드. 주문할 수 없는 품목은 체크를 막는다 */
function SupplierList({ tab, orderable, chosen, unchecked, onToggle, onToggleAll }) {
  const kind = tab.supplierId ? KIND_LABEL[supplierKind({ name: tab.supplierName, orderChannel: tab.orderChannel })] : null
  if (tab.lines.length === 0) {
    return <p className="py-6 text-center text-label text-ink-sub">{tab.supplierName}에서 살 부족 재고는 없어요</p>
  }
  return (
    <section aria-label={tab.supplierName ?? '주요 거래처 없음'} className="flex flex-col gap-2">
      <div className="flex items-baseline gap-2 border-b border-line pb-2">
        <span className="text-caption text-ink-sub">{kind ? `${kind} · ` : ''}부족 재고 {tab.lines.length}개</span>
        {orderable.length > 0 && (
          <button type="button" onClick={onToggleAll} className="ml-auto min-h-8 cursor-pointer rounded-md px-2 text-caption font-bold text-woori-deep hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-woori-blue">
            {chosen.length === orderable.length ? '전체 해제' : '전체 선택'}
          </button>
        )}
      </div>
      <ul className="flex flex-col gap-2">
        {tab.lines.map((line) => {
          const can = isOrderableLine(line)
          return (
            <li key={line.row.itemId}>
              <OverviewItem {...line} selectable={can} checked={can && !unchecked.has(line.row.itemId)} onToggle={() => onToggle(line.row.itemId)} />
            </li>
          )
        })}
      </ul>
    </section>
  )
}

function OverviewItem({ row, need, item, price, total, selectable, checked, onToggle }) {
  const qty = stockQtyParts(row)
  const unit = need?.purchaseUnit ?? row.purchaseUnit ?? item?.data?.purchaseUnit ?? ''
  const supplier = need?.supplierId ? need.supplierName : null
  const orderQty = need?.orderQty === null || need?.orderQty === undefined ? null : Number(need.orderQty)

  // 0 은 입고 예정으로 채워질 때(COVERED_BY_INCOMING)만 '입고 예정으로 충분'. 그 밖의 0 은 목표만큼 이미 있다는 뜻
  const zeroText = need?.reasons?.includes('COVERED_BY_INCOMING') ? '입고 예정으로 충분' : '추가 주문 필요 없음'
  const orderText = orderQty === null ? '계산 전' : orderQty <= 0 ? zeroText : `${formatNumber(orderQty, 1)}${unit}`
  const priceText = item?.isPending ? '불러오는 중' : price === null ? null : `${won(price)}원 / 1${unit}`
  const totalText = total !== null ? `${won(total)}원` : !supplier ? '주요 거래처를 정하면 계산해요' : price === null ? '단가를 넣으면 계산해요' : '—'

  return (
    <section aria-label={row.name} className={`flex flex-col gap-2 rounded-input p-4 ${checked ? 'bg-woori-tint/60 ring-1 ring-woori-blue/40' : 'bg-surface-muted'}`}>
      <label className={`flex min-h-6 items-center gap-2.5 ${selectable ? 'cursor-pointer' : 'cursor-not-allowed'}`}>
        <input
          type="checkbox"
          checked={checked}
          disabled={!selectable}
          onChange={onToggle}
          aria-label={`${row.name} 주문하기`}
          className="size-5 shrink-0 accent-woori-deep disabled:opacity-40"
        />
        <h4 className={`text-body font-bold ${selectable ? 'text-ink' : 'text-ink-sub'}`}>{row.name}</h4>
      </label>
      <dl className="flex flex-col gap-1.5 text-label">
        <Row label="지금 재고" value={qty ? `${qty.main}${qty.sub ? ` (${qty.sub})` : ''}` : '수량 모름'} />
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
