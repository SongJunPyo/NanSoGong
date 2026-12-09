import { useParams } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Button, Card, H1, HeadRow, KV, P, Pill } from '@/components/common/ui'
import { EmptyState } from '@/components/ui/empty-state'
import { SkeletonCard } from '@/components/ui/loading'
import { won } from '@/lib/format'
import { canReceive, orderView } from '@/features/purchase/suggestionModel'
import { usePurchaseOrder } from '@/features/purchase/suggestionQueries'

const qty = (value) => Number(value).toLocaleString('ko-KR')

/**
 * 26 발주 상세 (UF-13 · UF-14) — 발주 현황(26-0) 카드에서 연다. 서버 발주 상세(GET …/purchase-orders/{id})
 *   품목마다 주문 · 도착 · 남은 수량 (구매 단위). 받을 줄이 남은 주문 들어간 발주면 [입고 확인](27)
 *   결제 전 쇼핑몰 발주는 [결제 화면으로](24-4). 주문 대기(보내기 전)는 주문 대기 화면(24-3)이 맡는다
 */
export default function OrderStatusPage() {
  const { id } = useParams()
  const order = usePurchaseOrder(id)
  return (
    <Screen title="발주 상세">
      {order.isPending ? (
        <SkeletonCard lines={4} />
      ) : order.isError ? (
        <EmptyState kind="error" description={order.error.message} action={<Button onClick={() => order.refetch()}>다시 시도</Button>} />
      ) : (
        <Detail order={order.data} />
      )}
    </Screen>
  )
}

function Detail({ order }) {
  const view = orderView({ ...order, checkoutState: order.checkout?.state ?? null })
  const total = order.totalAmount === null ? null : Number(order.totalAmount)
  return (
    <>
      <div className="flex flex-col gap-2">
        <div className="flex flex-wrap items-center gap-1.5">
          <Pill tone={view.tone}>{view.status}</Pill>
        </div>
        <H1>{view.title}</H1>
        <P>{view.sub}</P>
      </div>

      {order.lines.map((line) => {
        const unit = line.purchaseUnit || '개'
        return (
          <Card key={line.id}>
            <HeadRow title={line.itemName ?? line.productName ?? '품목'} size="text-base">
              {line.lineStatus === 'RECEIVED' && <Pill tone="ok">다 받음</Pill>}
              {line.lineStatus === 'CLOSED_REMAINING' && <Pill tone="gray">정리됨</Pill>}
            </HeadRow>
            {line.productName && line.productName !== line.itemName && <P small>{line.productName}</P>}
            <KV label="주문 · 도착 · 남음" value={`${qty(line.quantity)} · ${qty(line.arrivedQty)} · ${qty(line.remainingQty)}${unit}`} />
            {Number(line.damagedQty) + Number(line.wrongQty) > 0 && (
              <KV label="파손 · 오배송" value={`${qty(line.damagedQty)} · ${qty(line.wrongQty)}${unit}`} tone="warn" />
            )}
            {line.closeReason && <P small>정리 이유: {line.closeReason}</P>}
          </Card>
        )
      })}

      {total !== null && (
        <Card tone="line">
          <KV label="총액 (배송비 포함)" value={`${won(total)}원`} />
        </Card>
      )}

      {canReceive(order) ? (
        <Button to={`/receiving?order=${order.id}`}>입고 확인</Button>
      ) : view.to?.startsWith('/orders/checkout') ? (
        <Button to={view.to}>결제 화면으로</Button>
      ) : null}
    </>
  )
}
