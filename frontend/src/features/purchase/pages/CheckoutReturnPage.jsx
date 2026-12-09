import { useEffect, useRef, useState } from 'react'
import { useSearchParams } from 'react-router-dom'
import { CircleCheck } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Button } from '@/components/common/ui'
import { EmptyState } from '@/components/ui/empty-state'
import { useCheckPayment, usePurchaseOrder } from '@/features/purchase/suggestionQueries'

/**
 * 24-5 결제 돌아오기 (#466 · #408, #457 결정 10) — 쇼핑몰에서 결제한 뒤 돌아오는 화면. ?checkoutId=…
 *   쇼핑몰이 보낸 값을 그대로 믿지 않는다: 결제 확인을 요청하고(POST …/payment-checks) 서버가 쇼핑몰 주문 내역으로
 *   PAID 를 기록할 때까지 "확인 중"으로 둔다 (발주 상세를 2초마다 읽음). checkoutId 가 없으면 결제 목록으로
 */
export default function CheckoutReturnPage() {
  const [params] = useSearchParams()
  const checkoutId = params.get('checkoutId')
  const check = useCheckPayment()
  const [orderId, setOrderId] = useState(null)
  const asked = useRef(false)

  useEffect(() => {
    if (asked.current || !checkoutId) return
    asked.current = true
    check.mutate(checkoutId, { onSuccess: (order) => setOrderId(order.id) })
  }, [check, checkoutId])

  return (
    <Screen title="결제 확인" back={false}>
      {!checkoutId ? (
        <EmptyState kind="no-results" title="어떤 주문서인지 알 수 없어요" description="결제 화면에서 결제 상태를 확인해 주세요."
          action={<Button to="/orders/checkout">결제 화면으로</Button>} />
      ) : check.isError ? (
        <EmptyState kind="error" description={check.error.message} action={<Button to="/orders/checkout">결제 화면으로</Button>} />
      ) : (
        <PaymentStatus orderId={orderId} />
      )}
    </Screen>
  )
}

function PaymentStatus({ orderId }) {
  const order = usePurchaseOrder(orderId)
  const state = order.data?.checkout?.state
  if (state === 'PAID') {
    return (
      <section role="status" aria-live="polite" className="flex flex-col items-center gap-3 px-4 py-12 text-center">
        <CircleCheck size={56} className="text-success" aria-hidden="true" />
        <p className="text-h2 font-bold text-ink">결제 완료</p>
        <p className="text-label text-ink-sub">주문이 들어갔어요. 도착하면 발주 상세의 [입고 확인]에서 수량을 확인해 주세요.</p>
        <Button to={`/orders/${orderId}`}>발주 상세 보기</Button>
      </section>
    )
  }
  if (state === 'AWAITING_PAYMENT') {
    return (
      <EmptyState kind="no-results" title="아직 결제가 확인되지 않았어요"
        description={order.data.checkout.message ?? '쇼핑몰에서 결제를 마쳤는지 확인한 뒤 결제 화면에서 다시 확인해 주세요.'}
        action={<Button to={`/orders/checkout?order=${orderId}`}>결제 화면으로</Button>} />
    )
  }
  if (state === 'FAILED') {
    return <EmptyState kind="error" title="주문서가 만료됐어요" description={order.data.checkout.message ?? undefined}
      action={<Button to="/orders/queue">주문 대기 보기</Button>} />
  }
  return (
    <section role="status" aria-live="polite" className="flex flex-col items-center gap-3 px-4 py-12 text-center">
      <span className="size-10 animate-spin rounded-full border-4 border-woori-tint border-t-woori-deep" aria-hidden="true" />
      <p className="text-h2 font-bold text-ink">결제를 확인하고 있어요</p>
      <p className="text-label text-ink-sub">쇼핑몰 주문 내역에서 이 주문서의 결제를 확인하는 중이에요.</p>
    </section>
  )
}
