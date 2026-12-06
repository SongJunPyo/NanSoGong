import { Screen } from '@/components/common/layout'
import { Button, Card, Divider, H1, KV, P, Pill } from '@/components/common/ui'
import { EmptyState } from '@/components/ui/empty-state'
import { toast } from '@/components/ui/toast'
import { won } from '@/lib/format'
import { checkout as demo } from '@/features/purchase/mock'
import { expiresText, openCheckout } from '@/features/purchase/checkout'

/**
 * 24-4 결제만 남았어요 (#466, #457 결정 10) — AI 가 만든 주문서 링크를 폰 기본 브라우저로 열어 쇼핑몰 화면에서 결제한다
 *   "결제만 남았어요" 알림이 이 화면으로 온다. 결제가 끝나면 쇼핑몰이 결제 돌아오기 화면(24-5)으로 돌려보낸다
 *   🚨 시연용: [주문서 만들기] 서버 API(#408)가 없어 목업 주문서(mock.checkout)를 보여 준다
 */
export default function CheckoutPage() {
  const order = demo
  const deadline = expiresText(order.checkoutExpiresAt)

  const pay = () => {
    if (!openCheckout(order.checkoutUrl)) toast('주문서 링크를 열 수 없어요', { tone: 'error' })
  }

  return (
    <Screen title="결제" backTo="/orders">
      <div className="flex flex-col gap-2">
        <Pill tone="amber">시연용 화면</Pill>
        <H1>{`${order.supplierName} 결제만 남았어요`}</H1>
        <P tone="ink">AI가 주문서를 채웠어요. 쇼핑몰 화면에서 금액을 확인하고 결제해 주세요.</P>
      </div>
      {deadline === null ? (
        <EmptyState kind="error" title="주문서가 만료됐어요" description="주문 대기에서 [주문서 만들기]를 다시 눌러 주세요." action={<Button to="/orders/queue">주문 대기 보기</Button>} />
      ) : (
        <>
          <Card>
            <ul className="flex flex-col gap-1.5">
              {order.lines.map((line) => (
                <li key={line.itemName} className="text-label text-ink">
                  {line.itemName} · {line.productName} × {line.qty}개
                </li>
              ))}
            </ul>
            <Divider />
            <KV label="상품 금액" value={`${won(order.itemsAmount)}원`} />
            <KV label="배송비" value={`${won(order.shippingFee)}원`} />
            <div className="flex items-baseline justify-between">
              <span className="text-label font-bold text-ink">결제 금액</span>
              <span className="num text-h2 font-bold text-woori-deep">{won(order.totalAmount)}원</span>
            </div>
            <p className="text-caption text-ink-sub">{deadline}</p>
          </Card>
          <Button onClick={pay}>{order.supplierName}에서 결제하기</Button>
          <P>휴대폰 기본 브라우저에서 열려요. 결제가 끝나면 난소공으로 돌아와요.</P>
        </>
      )}
    </Screen>
  )
}
