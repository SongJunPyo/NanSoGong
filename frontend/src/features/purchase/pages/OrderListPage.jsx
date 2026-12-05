import { useEffect, useState } from 'react'
import { Link, useLocation, useSearchParams } from 'react-router-dom'
import { PackageCheck } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import InventoryTabs from '@/features/inventory/components/InventoryTabs'
import InventoryHeader from '@/features/inventory/components/InventoryHeader'
import { Button, Card, Divider, HeadRow, P, Pill } from '@/components/common/ui'
import { useDeliveries, useOrderRecommendation, useOrders } from '@/features/purchase/queries'
import { pendingRecItems } from '@/features/purchase/approval'
import { won } from '@/lib/format'
import { EmptyState } from '@/components/ui/empty-state'

const TABS = [
  { id: 'progress', label: '진행 중' },
  { id: 'done', label: '완료' },
  { id: 'issue', label: '실패·확인 필요' },
]

/**
 * 26-0 발주 현황 (UF-13 4 · UF-14) — 탭을 누르면 그 상태의 발주만 보여 준다
 *   주문을 마치고 아직 다 받지 않은 발주(입고 줄이 남은 발주)에만 [입고 확인]을 붙인다. 받을 발주가 위로 온다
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
      <div role="tablist" aria-label="발주 상태" className="flex flex-wrap gap-2">
        {TABS.map((t) => {
          const on = tab === t.id
          return (
            <button
              key={t.id}
              type="button"
              role="tab"
              aria-selected={on}
              onClick={() => setTab(t.id)}
              className={`rounded-chip px-3.5 py-2 text-[13px] ${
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
      <OrderRecommendationSection />
    </Screen>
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

/**
 * 발주 추천 (UF-12) — 예상 판매량을 바탕으로 AI 가 고른 품목. 발주 현황 아래에 둔다
 *   아직 승인하지 않은 품목만 보여 주고, [추천 보고 발주하기] 로 24 발주 추천 화면에서 검토 · 승인한다
 *   총액 = 남은 품목 금액 + 배송비 (홈 '발주 승인' · 발주 추천 화면과 같은 계산)
 */
function OrderRecommendationSection() {
  const { data: rec } = useOrderRecommendation()
  const { hash } = useLocation()
  // 매출 분석의 [매출 기반 AI 발주 추천 보기] 로 들어오면 (#order-recommendation) 이 섹션으로 바로 내려간다
  useEffect(() => {
    if (hash !== '#order-recommendation') return
    const reduce = window.matchMedia('(prefers-reduced-motion: reduce)').matches
    requestAnimationFrame(() => document.getElementById('order-recommendation')?.scrollIntoView({ block: 'start', behavior: reduce ? 'instant' : 'smooth' }))
  }, [hash])
  const pending = pendingRecItems(rec)
  const shipping = Number(String(rec.shipping).replace(/[^\d]/g, '')) || 0
  const total = pending.reduce((sum, it) => sum + it.price, 0) + (pending.length ? shipping : 0)

  return (
    <section id="order-recommendation" tabIndex={-1} aria-labelledby="order-rec-title" className="mt-4 flex scroll-mt-40 flex-col gap-2.5 outline-none">
      <div className="flex flex-wrap items-center gap-2">
        <h2 id="order-rec-title" className="text-h2 font-bold text-ink">
          발주 추천
        </h2>
        <Pill tone="blue">AI · 예상 판매 기반</Pill>
      </div>
      <P small tone="mute">
        다음 입고까지 팔릴 양을 예측해서 모자랄 재료를 골랐어요.
      </P>
      {pending.length === 0 ? (
        <EmptyState kind="done" compact title="지금 추천할 발주가 없어요" description="추천한 품목을 모두 승인했어요. 새 추천이 생기면 여기에 보여 드려요." />
      ) : (
        <Card>
          {pending.map((it, i) => (
            <div key={it.id} className="flex flex-col gap-2.5">
              {i > 0 && <Divider />}
              <div className="flex items-start gap-2">
                <div className="flex min-w-0 flex-col gap-0.5">
                  <span className="text-body font-bold text-ink">
                    {it.product} × {it.qty.toLocaleString('ko-KR')}
                  </span>
                  {it.reason && <span className="text-caption text-ink-sub">{it.reason}</span>}
                </div>
                <span className="num ml-auto shrink-0 text-body font-bold text-ink">{won(it.price)}원</span>
              </div>
            </div>
          ))}
          <Divider />
          <div className="flex items-center gap-2">
            <span className="text-label text-ink-sub">배송비 포함 {pending.length}개 품목</span>
            <span className="num ml-auto text-h2 font-bold text-woori-deep">{won(total)}원</span>
          </div>
          {rec.approvedIds.length > 0 && (
            <P small tone="mute">
              {rec.approvedIds.length}개 품목은 이미 승인했어요.
            </P>
          )}
          <Button className="assistant-action" to="/orders/recommendation">추천 보고 발주하기</Button>
        </Card>
      )}
    </section>
  )
}
