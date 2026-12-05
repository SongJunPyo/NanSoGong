import { useState } from 'react'
import { Link } from 'react-router-dom'
import { ExternalLink, Phone } from 'lucide-react'
import { Button, Card, Eyebrow, H1, HeadRow, KV, P, Stepper } from '@/components/common/ui'
import { ButtonLoading } from '@/components/ui/loading'
import { Badge } from '@/components/ui/badge'
import { toast } from '@/components/ui/toast'
import { won } from '@/lib/format'
import { newId } from '@/utils/id'
import { telHref } from '@/features/inventory/orderMethod'
import { useConfirmStockOrder } from '@/features/purchase/queries'

const STEPS = {
  online: ['발주 신청', '결제', '배송', '입고 완료'],
  store: ['발주 신청', '전화 주문', '배송', '입고 완료'],
  api: ['발주 신청', '배송', '입고 완료'],
}

// 바깥 주소 · 전화 링크를 버튼 모양으로 (공용 Button 은 앱 안 주소만 받는다)
const LINK_BUTTON =
  'inline-flex h-[52px] w-full items-center justify-center gap-1.5 rounded-button px-4 text-base font-bold transition active:scale-[.98] bg-woori-deep text-white focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue'

/**
 * 26 발주 상세 — 재고 화면 [발주 신청]으로 만든 발주 한 건 (api/purchase.js requestStockOrder, source: 'stock')
 *   online : 결제 대기 → [결제하러 가기] (지금은 상품 페이지. 데모 쇼핑몰 연결 뒤에는 AI 가 채운 주문서 링크) → [결제했어요]
 *   store  : 직접 주문 필요 → [전화하기] → [주문했어요]
 *   api    : 주문 완료 → 도착하면 입고 확인
 *   주문을 마친 뒤에만 입고 확인을 연다. 시연용이라 실제 거래처 전송 · 서버 재고의 '입고 예정'은 없다 (화면에 늘 적어 둔다)
 */
export default function StockOrderDetail({ order }) {
  const confirm = useConfirmStockOrder()
  const [requestId] = useState(() => newId()) // 두 번 눌러도 한 번만 반영
  const { item, kind } = order
  const steps = STEPS[kind] ?? STEPS.store
  const current = order.group === 'done' ? steps.length - 1 : order.ordered ? steps.length - 2 : 1 // 주문 전 = 결제 · 전화 주문, 주문 뒤 = 배송

  const done = () =>
    confirm.mutate(
      { requestId, orderId: order.id },
      {
        onSuccess: () => toast('주문을 마쳤어요. 도착하면 입고 확인에서 받은 수량을 확인해요', { tone: 'info' }),
        onError: (err) => toast(err.message, { tone: 'error' }),
      },
    )

  return (
    <>
      <Eyebrow>{`${order.approvedAt} 발주 신청 · 재고 화면`}</Eyebrow>
      <H1>{order.title}</H1>
      <Card tone={order.ordered ? undefined : 'amber'}>
        <HeadRow title={item.supplier} size="text-base">
          <Badge>{order.status}</Badge>
        </HeadRow>
        <Stepper steps={steps} current={current} />
        <KV label="예상 금액 (배송비 빼고)" value={item.price === null ? '—' : `${won(item.price)}원`} />
        <KV label="도착 예정" value={item.arrive} />
      </Card>

      {!order.ordered && kind === 'online' && (
        <>
          <P tone="ink">결제는 쇼핑몰에서 사장님이 직접 해요. 결제를 마치면 [결제했어요]를 눌러 주세요. 그때부터 입고 확인을 할 수 있어요.</P>
          {order.payUrl ? (
            <a href={order.payUrl} target="_blank" rel="noopener noreferrer" className={LINK_BUTTON}>
              결제하러 가기
              <ExternalLink size={18} aria-hidden="true" />
              <span className="sr-only">(새 창)</span>
            </a>
          ) : (
            <MissingLink itemId={order.stockItemId} text="상품 주소가 없어 결제 페이지를 열 수 없어요." label="품목 수정에서 상품 주소 넣기" />
          )}
          <ButtonLoading variant="outline" loading={confirm.isPending} loadingText="기록하고 있어요" onClick={done}>
            결제했어요
          </ButtonLoading>
        </>
      )}

      {!order.ordered && kind !== 'online' && (
        <>
          <P tone="ink">앱이 대신 주문하지 않았어요. {item.supplier}에 직접 주문하고 [주문했어요]를 눌러 주세요. 그때부터 입고 확인을 할 수 있어요.</P>
          {order.phone ? (
            <a href={telHref(order.phone)} className={LINK_BUTTON}>
              <Phone size={18} aria-hidden="true" />
              전화하기 · {order.phone}
            </a>
          ) : (
            <MissingLink itemId={order.stockItemId} text="등록된 전화번호가 없어요." label="품목 수정에서 거래처 확인하기" />
          )}
          <ButtonLoading variant="outline" loading={confirm.isPending} loadingText="기록하고 있어요" onClick={done}>
            주문했어요
          </ButtonLoading>
        </>
      )}

      {order.ordered && order.group !== 'done' && (
        <>
          <P tone="mute" small>
            주문을 마쳤어요. 도착하면 입고 확인에서 받은 수량을 확인해요.
          </P>
          <Button variant="outline" to={`/receiving?order=${order.id}`}>
            입고 확인하기
          </Button>
        </>
      )}

      <P tone="mute" small>
        시연용 발주예요. 실제 거래처 전송과 재고의 '입고 예정'에는 반영되지 않아요.
      </P>
      <Button variant="secondary" to="/orders">
        발주 현황으로
      </Button>
    </>
  )
}

function MissingLink({ itemId, text, label }) {
  return (
    <P small tone="mute">
      {text}{' '}
      <Link to={`/inventory/items/${itemId}/edit`} className="font-bold text-woori-deep underline underline-offset-4">
        {label}
      </Link>
    </P>
  )
}
