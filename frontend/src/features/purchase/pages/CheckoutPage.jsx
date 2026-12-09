import { useSearchParams } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Button, Card, Divider, H1, H2, KV, P, Pill } from '@/components/common/ui'
import { ButtonLoading } from '@/components/ui/loading'
import { EmptyState } from '@/components/ui/empty-state'
import { toast } from '@/components/ui/toast'
import { won } from '@/lib/format'
import { expiresText, openCheckout } from '@/features/purchase/checkout'
import { checkoutStateText } from '@/features/purchase/suggestionModel'
import { useAwaitingPayments, useCheckPayment, usePurchaseOrder } from '@/features/purchase/suggestionQueries'
import { useAiSheetOpen } from '@/store/useAiJobNoticeStore'

/**
 * 24-4 결제만 남았어요 (#466 · #408, #457 결정 10) — AI 가 만든 주문서 링크를 폰 기본 브라우저로 열어 쇼핑몰 화면에서 결제한다
 *   ?order=발주번호 : [주문서 만들기] 직후. 그 발주의 주문서 상태를 2초마다 보고(만드는 중), 결제 카드 · 실패 안내를 보여 준다
 *   주소에 order 가 없으면 결제만 남은 주문서 목록 (GET …/purchase-orders/checkouts)
 *   알림(푸시)이 아직 없어 "결제만 남았어요" 알림 대신 이 화면을 쓴다
 */
export default function CheckoutPage() {
  const [params] = useSearchParams()
  const orderId = params.get('order')
  return <Screen title="결제">{orderId ? <OneOrder orderId={orderId} /> : <AwaitingList />}</Screen>
}

function OneOrder({ orderId }) {
  const order = usePurchaseOrder(orderId)
  // 이 화면이 주문서 상태를 바로 보여 주므로, 보고 있는 동안 다 만들어지면 AI 도우미가 따로 알리지 않는다
  useAiSheetOpen(`CHECKOUT:${orderId}`, true)
  if (order.isPending) return <p role="status" className="py-10 text-center text-label text-ink-sub">주문서를 불러오고 있어요</p>
  if (order.isError) return <EmptyState kind="error" description={order.error.message} action={<Button onClick={() => order.refetch()}>다시 시도</Button>} />
  const checkout = order.data.checkout
  if (!checkout) return <EmptyState kind="no-results" title="주문서가 없어요" action={<Button to="/orders/queue">주문 대기 보기</Button>} />
  if (checkout.state === 'CREATING') {
    return (
      <section role="status" className="flex flex-col items-center gap-3 px-4 py-12 text-center">
        <span className="size-10 animate-spin rounded-full border-4 border-woori-tint border-t-woori-deep" aria-hidden="true" />
        <p className="text-h2 font-bold text-ink">{order.data.supplierName} 주문서를 만들고 있어요</p>
        <p className="text-label text-ink-sub">AI가 쇼핑몰에서 상품을 담고 주문서까지 채워요. 결제는 하지 않아요. 이 화면을 나가도 계속 만들어요.</p>
      </section>
    )
  }
  if (checkout.state === 'FAILED') {
    return (
      <EmptyState kind="error" title="주문서를 만들지 못했어요" description={checkout.message ?? undefined}
        action={<Button to="/orders/queue">주문 대기 보기</Button>} />
    )
  }
  return <CheckoutCard order={order.data} />
}

function AwaitingList() {
  const list = useAwaitingPayments()
  if (list.isPending) return <p role="status" className="py-10 text-center text-label text-ink-sub">결제할 주문서를 불러오고 있어요</p>
  if (list.isError) return <EmptyState kind="error" description={list.error.message} action={<Button onClick={() => list.refetch()}>다시 시도</Button>} />
  if (list.data.length === 0) {
    return <EmptyState kind="done" title="결제할 주문서가 없어요" description="주문 대기에서 [주문서 만들기]를 누르면 여기에 결제할 주문서가 생겨요."
      action={<Button to="/orders/queue">주문 대기 보기</Button>} />
  }
  return list.data.map((order) => <CheckoutCard key={order.id} order={order} />)
}

/** 결제 카드 — 결제만 남음 · 결제 확인 중 · 결제 완료 */
function CheckoutCard({ order }) {
  const check = useCheckPayment()
  const { checkout } = order
  const deadline = expiresText(checkout.checkoutExpiresAt)
  const paid = checkout.state === 'PAID'
  const pay = () => {
    if (!openCheckout(checkout.checkoutUrl)) toast('주문서 링크를 열 수 없어요', { tone: 'error' })
  }
  const confirm = () =>
    check.mutate(checkout.checkoutId, { onError: (error) => toast(error.message, { tone: 'error' }) })

  return (
    <Card>
      <div className="flex flex-wrap items-center gap-1.5">
        <H2>{order.supplierName}</H2>
        <Pill tone={paid ? 'ok' : 'amber'}>{checkoutStateText(checkout)}</Pill>
      </div>
      {!paid && <H1>{`${order.supplierName} 결제만 남았어요`}</H1>}
      {checkout.message && <P tone="ink">{checkout.message}</P>}
      <ul className="flex flex-col gap-1.5">
        {order.lines.filter((line) => line.lineStatus !== 'CLOSED_REMAINING').map((line) => (
          <li key={line.id} className="text-label text-ink">
            {line.itemName} · {line.productName} × {Number(line.quantity).toLocaleString('ko-KR')}
          </li>
        ))}
      </ul>
      {checkout.excludedItems?.length > 0 && (
        <P>품절로 빠진 품목: {checkout.excludedItems.map((item) => item.itemName ?? '품목').join(', ')} — 다시 제안해 드려요.</P>
      )}
      <Divider />
      <KV label="배송비" value={`${won(Number(checkout.shippingFee ?? 0))}원`} />
      <div className="flex items-baseline justify-between">
        <span className="text-label font-bold text-ink">{paid ? '결제한 금액' : '결제 금액'}</span>
        <span className="num text-h2 font-bold text-woori-deep">{won(Number(paid ? order.paidAmount : checkout.totalAmount))}원</span>
      </div>
      {!paid && <p className="text-caption text-ink-sub">{deadline ?? '주문서가 만료됐어요. 주문 대기에서 다시 만들어 주세요'}</p>}
      {!paid && deadline && (
        <>
          <Button onClick={pay}>{order.supplierName}에서 결제하기</Button>
          <ButtonLoading variant="outline" loading={check.isPending || checkout.state === 'CHECKING_PAYMENT'} loadingText="결제를 확인하고 있어요" onClick={confirm}>
            결제했어요 · 결제 확인
          </ButtonLoading>
          <P>휴대폰 기본 브라우저에서 열려요. 결제가 끝나면 난소공으로 돌아와요.</P>
        </>
      )}
    </Card>
  )
}
