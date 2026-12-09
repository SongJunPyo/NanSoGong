import { useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import InventoryTabs from '@/features/inventory/components/InventoryTabs'
import InventoryHeader from '@/features/inventory/components/InventoryHeader'
import { Button, Card, H2, HeadRow, P, Pill } from '@/components/common/ui'
import { ButtonLoading } from '@/components/ui/loading'
import { useActivePurchaseOrders, useDonePurchaseOrders, useOrderQueues } from '@/features/purchase/suggestionQueries'
import { queueSummary } from '@/features/purchase/suggestionModel'
import { FROM_ORDERS } from '@/features/purchase/useBackToList'
import { EmptyState } from '@/components/ui/empty-state'

const TABS = [
  { id: 'progress', label: '진행 중' },
  { id: 'done', label: '완료' },
  { id: 'issue', label: '실패·확인 필요' },
]

/**
 * 26-0 발주 현황 (UF-13 4 · UF-14) — 탭을 누르면 그 상태의 발주만 보여 준다
 *   발주 제안(24) · 주문 대기(24-3)는 여기에 두지 않는다 — 품목 상세 [발주 추천 받기] · 홈 · AI 도우미에서 간다
 *   발주는 서버(GET …/purchase-orders)에서 읽는다. 진행 중 · 실패·확인 필요는 끝나지 않은 발주 전부, 완료는 20건씩 [더 보기]
 *   주문 대기(승인했지만 주문서 · 결과 입력 전)는 목록에 넣지 않고 위에 안내 카드로 보여 준다: 입고 예정에는 이미 들어가 있어
 *     품목 화면이 '입고 예정으로 충분'이라고 할 때 사장님이 여기서 찾을 수 있게 한다. 주문 대기의 뒤로 가기가 이 화면으로 오게 FROM_ORDERS 를 넘긴다
 *   카드를 누르면 발주 상세(26) → 받을 줄이 남았으면 [입고 확인](27). 결제 전 쇼핑몰 발주는 결제 화면(24-4)
 *   ?tab=issue : 처음 열 탭 (승인한 품목에 쿠팡 등 직접 주문이 있으면 '실패·확인 필요'로 연다 — 사장님이 손볼 발주부터)
 */
export default function OrderListPage() {
  const active = useActivePurchaseOrders()
  const done = useDonePurchaseOrders()
  const waiting = queueSummary(useOrderQueues().data)
  const [params] = useSearchParams()
  const [tab, setTab] = useState(() => (TABS.some((t) => t.id === params.get('tab')) ? params.get('tab') : 'progress'))
  const list = tab === 'done' ? done : active
  const activeOrders = active.data ?? []
  const count = (id) => (id === 'done' ? done.data?.total : active.data ? activeOrders.filter((o) => o.group === id).length : undefined)
  const shown = tab === 'done' ? done.data?.orders ?? [] : activeOrders.filter((o) => o.group === tab)

  return (
    <Screen title="재고" back={false} tab wide compact>
      <InventoryTabs />
      <InventoryHeader title="발주 현황" demo={false} description="보낸 발주가 어디까지 왔는지 확인해요." />
      {waiting.malls > 0 && (
        <Card tone="line" to="/orders/queue" state={FROM_ORDERS}>
          <div className="flex items-center justify-between gap-2">
            <div className="flex flex-wrap items-center gap-1.5">
              <H2>주문 대기 {waiting.malls}곳</H2>
              {waiting.overdue > 0 && <Pill tone="warn">단골 가게 {waiting.overdue}곳 결과 미입력</Pill>}
            </div>
            <span className="text-label font-bold text-woori-deep">보기 ›</span>
          </div>
          <P small>
            승인한 {waiting.lines}개 품목이 아직 주문 전이에요. 입고 예정에는 들어가 있어요. 쇼핑몰은 [주문서 만들기], 단골 가게는 [주문 결과 입력]을 하면
            여기 '진행 중'에 나와요.
          </P>
        </Card>
      )}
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
              {t.label} <span className="num">{count(t.id) ?? '–'}</span>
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
        <>
          {shown.map((o) => <OrderCard key={o.id} order={o} />)}
          {tab === 'done' && done.hasNextPage && (
            <ButtonLoading variant="outline" loading={done.isFetchingNextPage} loadingText="불러오고 있어요" onClick={() => done.fetchNextPage()}>
              더 보기
            </ButtonLoading>
          )}
        </>
      )}
    </Screen>
  )
}

/** 발주 카드 — 갈 화면(to)이 있으면 링크로 */
function OrderCard({ order }) {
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
    </Card>
  )
}
