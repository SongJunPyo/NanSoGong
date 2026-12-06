import { useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { PackageCheck } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import InventoryTabs from '@/features/inventory/components/InventoryTabs'
import InventoryHeader from '@/features/inventory/components/InventoryHeader'
import { Button, Card, HeadRow, P, Pill } from '@/components/common/ui'
import { useDeliveries, useOrders } from '@/features/purchase/queries'
import { EmptyState } from '@/components/ui/empty-state'
import { won } from '@/lib/format'
import { queueSummary } from '@/features/purchase/suggestionModel'
import { useOpenPurchaseSuggestions, useOrderQueues } from '@/features/purchase/suggestionQueries'

const TABS = [
  { id: 'progress', label: '진행 중' },
  { id: 'done', label: '완료' },
  { id: 'issue', label: '실패·확인 필요' },
]

/**
 * 26-0 발주 현황 (UF-13 4 · UF-14) — 탭을 누르면 그 상태의 발주만 보여 준다
 *   주문을 마치고 아직 다 받지 않은 발주(입고 줄이 남은 발주)에만 [입고 확인]을 붙인다. 받을 발주가 위로 온다
 *   위쪽 바로가기: 결정 전 발주 제안(24) · 쇼핑몰별 주문 대기(24-3) 수 (서버 API). 아래 발주 목록은 아직 목업이다
 *   ?tab=issue : 처음 열 탭 (승인한 품목에 쿠팡 등 직접 주문이 있으면 '실패·확인 필요'로 연다 — 사장님이 손볼 발주부터)
 */
export default function OrderListPage() {
  const { data: orders } = useOrders()
  const deliveries = useDeliveries()
  const [params] = useSearchParams()
  const [tab, setTab] = useState(() => (TABS.some((t) => t.id === params.get('tab')) ? params.get('tab') : 'progress'))
  const receivable = new Set((deliveries.data ?? []).map((d) => d.orderId))
  const count = (id) => orders.filter((o) => o.group === id).length
  const shown = orders.filter((o) => o.group === tab).sort((a, b) => receivable.has(b.id) - receivable.has(a.id))

  return (
    <Screen title="재고" back={false} tab wide compact>
      <InventoryTabs />
      <InventoryHeader title="발주 현황" description="보낸 발주가 어디까지 왔는지 보고, 도착한 물건은 입고 확인해요." />
      <PurchaseShortcuts />
      <div role="tablist" aria-label="발주 상태" className="flex flex-wrap gap-1">
        {TABS.map((t) => {
          const on = tab === t.id
          return (
            <button
              key={t.id}
              type="button"
              role="tab"
              aria-selected={on}
              onClick={() => setTab(t.id)}
              className={`min-h-8 rounded-chip px-2.5 py-1 text-[12px] ${
                on ? 'bg-woori-deep font-bold text-white' : 'bg-surface-muted font-medium text-ink-sub'
              }`}
            >
              {t.label} <span className="num">{count(t.id)}</span>
            </button>
          )
        })}
      </div>
      {shown.length === 0 ? (
        <EmptyState
          kind={tab === 'issue' ? 'done' : 'no-filter'}
          compact
          title={tab === 'issue' ? '손볼 발주가 없어요' : '해당하는 발주가 없어요'}
        />
      ) : (
        shown.map((o) => <OrderCard key={o.id} order={o} receivable={receivable.has(o.id)} />)
      )}
    </Screen>
  )
}

/** 결정 전 발주 제안 · 주문 대기 바로가기 (없으면 숨긴다) */
function PurchaseShortcuts() {
  const suggestions = useOpenPurchaseSuggestions()
  const queues = useOrderQueues()
  const open = suggestions.data?.length ?? 0
  const summary = queueSummary(queues.data)
  if (open === 0 && summary.malls === 0) return null
  return (
    <div className="grid gap-2 sm:grid-cols-2">
      {open > 0 && (
        <Card tone="line" to="/orders/recommendation">
          <HeadRow title={`검토할 발주 제안 ${open}건`} size="text-base">
            <span className="text-label font-bold text-woori-deep">보기 ›</span>
          </HeadRow>
          <P small>AI가 찾은 후보를 고르고 승인해 주세요.</P>
        </Card>
      )}
      {summary.malls > 0 && (
        <Card tone="line" to="/orders/queue">
          <HeadRow title={`주문 대기 ${summary.malls}곳 · ${summary.lines}개 품목`} size="text-base">
            <span className="text-label font-bold text-woori-deep">보기 ›</span>
          </HeadRow>
          <P small>최대 {won(summary.total)}원 · [주문서 만들기]를 눌러야 주문이 나가요.</P>
        </Card>
      )}
    </div>
  )
}

/** 발주 카드 — 위쪽을 누르면 발주 상세, 받을 발주면 아래에 [입고 확인] (링크 안에 버튼을 넣지 않으려고 나눈다) */
function OrderCard({ order, receivable }) {
  return (
    <Card tone="line" gap="gap-3">
      <Link
        to={order.to}
        className="-m-1 flex flex-col gap-1.5 rounded-input p-1 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue"
      >
        <HeadRow title={order.title} size="text-base">
          <Pill tone={order.tone}>{order.status}</Pill>
        </HeadRow>
        <P small>{order.sub}</P>
      </Link>
      {receivable && (
        <Button variant="outline" to={`/receiving?order=${order.id}`}>
          <PackageCheck size={18} aria-hidden="true" className="mr-1.5" />
          입고 확인
        </Button>
      )}
    </Card>
  )
}
