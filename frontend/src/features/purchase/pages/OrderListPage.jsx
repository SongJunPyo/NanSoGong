import { useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { PackageCheck } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import InventoryTabs from '@/features/inventory/components/InventoryTabs'
import InventoryHeader from '@/features/inventory/components/InventoryHeader'
import { Button, Card, HeadRow, P, Pill } from '@/components/common/ui'
import { useDeliveries } from '@/features/purchase/queries'
import { usePurchaseOrders } from '@/features/purchase/suggestionQueries'
import { EmptyState } from '@/components/ui/empty-state'

const TABS = [
  { id: 'progress', label: '진행 중' },
  { id: 'done', label: '완료' },
  { id: 'issue', label: '실패·확인 필요' },
]

/**
 * 26-0 발주 현황 (UF-13 4 · UF-14) — 탭을 누르면 그 상태의 발주만 보여 준다
 *   주문을 마치고 아직 다 받지 않은 발주(입고 줄이 남은 발주)에만 [입고 확인]을 붙인다. 받을 발주가 위로 온다
 *   발주 제안(24) · 주문 대기(24-3)는 여기에 두지 않는다 — 품목 상세 [발주 추천 받기] · 홈 · AI 도우미에서 간다
 *   발주 목록은 서버(GET …/purchase-orders)에서 읽는다. 주문 대기(READY_TO_SEND)는 빼고, 결제 전 쇼핑몰 발주는 '결제 대기'로 보여 준다
 *   ?tab=issue : 처음 열 탭 (승인한 품목에 쿠팡 등 직접 주문이 있으면 '실패·확인 필요'로 연다 — 사장님이 손볼 발주부터)
 */
export default function OrderListPage() {
  const list = usePurchaseOrders()
  const orders = list.data ?? []
  const deliveries = useDeliveries()
  const [params] = useSearchParams()
  const [tab, setTab] = useState(() => (TABS.some((t) => t.id === params.get('tab')) ? params.get('tab') : 'progress'))
  const receivable = new Set((deliveries.data ?? []).map((d) => d.orderId))
  const count = (id) => orders.filter((o) => o.group === id).length
  const shown = orders.filter((o) => o.group === tab).sort((a, b) => receivable.has(b.id) - receivable.has(a.id))

  return (
    <Screen title="재고" back={false} tab wide compact>
      <InventoryTabs />
      <InventoryHeader title="발주 현황" demo={false} description="보낸 발주가 어디까지 왔는지 보고, 도착한 물건은 입고 확인해요." />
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
      {list.isPending ? (
        <p role="status" className="py-10 text-center text-label text-ink-sub">발주 현황을 불러오고 있어요</p>
      ) : list.isError ? (
        <EmptyState kind="error" compact description={list.error.message} action={<Button onClick={() => list.refetch()}>다시 시도</Button>} />
      ) : shown.length === 0 ? (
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

/** 발주 카드 — 갈 화면(to)이 있으면 위쪽을 링크로, 받을 발주면 아래에 [입고 확인] (링크 안에 버튼을 넣지 않으려고 나눈다) */
function OrderCard({ order, receivable }) {
  const head = (
    <>
      <HeadRow title={order.title} size="text-base">
        <Pill tone={order.tone}>{order.status}</Pill>
      </HeadRow>
      <P small>{order.sub}</P>
    </>
  )
  return (
    <Card tone="line" gap="gap-3">
      {order.to ? (
        <Link
          to={order.to}
          className="-m-1 flex flex-col gap-1.5 rounded-input p-1 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue"
        >
          {head}
        </Link>
      ) : (
        <div className="flex flex-col gap-1.5">{head}</div>
      )}
      {receivable && (
        <Button variant="outline" to={`/receiving?order=${order.id}`}>
          <PackageCheck size={18} aria-hidden="true" className="mr-1.5" />
          입고 확인
        </Button>
      )}
    </Card>
  )
}
