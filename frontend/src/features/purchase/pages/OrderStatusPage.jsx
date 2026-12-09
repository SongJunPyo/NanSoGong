import { useState } from 'react'
import { useParams } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Button, Card, H1, HeadRow, KV, P, Pill } from '@/components/common/ui'
import { EmptyState } from '@/components/ui/empty-state'
import { ButtonLoading, SkeletonCard } from '@/components/ui/loading'
import { Modal } from '@/components/ui/modal'
import { Sheet, SheetRadioList } from '@/components/ui/sheet'
import { toast } from '@/components/ui/toast'
import { won } from '@/lib/format'
import { CLOSE_REASONS, canCancel, canCloseLine, canReceive, orderView } from '@/features/purchase/suggestionModel'
import { useCancelOrder, useCloseLine, usePurchaseOrder } from '@/features/purchase/suggestionQueries'

const qty = (value) => Number(value).toLocaleString('ko-KR')

/**
 * 26 발주 상세 (UF-13 · UF-14) — 발주 현황(26-0) 카드에서 연다. 서버 발주 상세(GET …/purchase-orders/{id})
 *   품목마다 주문 · 도착 · 남은 수량 (구매 단위). 받을 줄이 남은 주문 들어간 발주면 [입고 확인](27)
 *   결제 전 쇼핑몰 발주는 [결제 화면으로](24-4). 주문 대기(보내기 전)는 주문 대기 화면(24-3)이 맡는다
 *   [안 온 수량 정리] (품목마다): 남은 수량을 더 받지 않는다 → 입고 예정에서 빠져 다시 부족하면 발주 추천에 잡힌다
 *   [발주 취소]: 잘못 기록한 직접 주문(단골 가게) · 보내기 전 발주를 기록에서 끝낸다. 실제 가게 · 쇼핑몰 주문은 취소하지 않는다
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
  const [closing, setClosing] = useState(null) // 안 온 수량을 정리할 줄
  const [canceling, setCanceling] = useState(false)
  const cancel = useCancelOrder()
  const cancelNow = () =>
    cancel.mutate(order.id, {
      onSuccess: () => {
        setCanceling(false)
        toast('발주를 취소했어요. 입고 예정에서 빠졌어요', { tone: 'info' })
      },
      onError: (error) => toast(error.message, { tone: 'error' }),
    })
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
            {canCloseLine(order, line) && (
              <Button variant="text" full={false} className="self-start" onClick={() => setClosing(line)}>
                안 온 수량 정리 ›
              </Button>
            )}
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
      {canCancel(order) && (
        <Button variant="secondary" onClick={() => setCanceling(true)}>
          발주 취소
        </Button>
      )}

      {closing && <CloseSheet orderId={order.id} line={closing} onClose={() => setClosing(null)} />}
      <Modal
        open={canceling}
        onOpenChange={setCanceling}
        title="발주를 취소할까요?"
        description="앱 기록에서만 끝내요. 가게에 이미 주문했다면 가게에도 따로 알려 주세요."
        confirmLabel="발주 취소"
        cancelLabel="닫기"
        tone="danger"
        confirmLoading={cancel.isPending}
        confirmLoadingText="취소하고 있어요"
        onConfirm={cancelNow}
      />
    </>
  )
}

/** 안 온 수량 정리 — 이유를 고르고(기타는 직접 입력) 남은 수량을 더 받지 않는다 */
function CloseSheet({ orderId, line, onClose }) {
  const close = useCloseLine()
  const [choice, setChoice] = useState('')
  const [text, setText] = useState('')
  const reason = choice === '기타' ? text.trim() : choice
  const save = () =>
    close.mutate(
      { purchaseOrderId: orderId, lineId: line.id, reason },
      {
        onSuccess: () => {
          toast('안 온 수량을 정리했어요. 다시 부족하면 발주 추천에 잡혀요', { tone: 'info' })
          onClose()
        },
        onError: (error) => toast(error.message, { tone: 'error' }),
      },
    )
  return (
    <Sheet
      open
      onOpenChange={(open) => !open && !close.isPending && onClose()} // 요청 중에 닫으면 결과 알림을 놓친다
      title="안 온 수량을 정리할까요?"
      description={`${line.itemName ?? line.productName ?? '품목'}의 남은 수량(${qty(line.remainingQty)}${line.purchaseUnit || '개'})을 더 받지 않아요. 이미 받은 수량과 재고는 그대로예요.`}
      footer={
        <>
          <Button variant="outline" disabled={close.isPending} onClick={onClose}>
            닫기
          </Button>
          <ButtonLoading loading={close.isPending} loadingText="정리하고 있어요" disabled={!reason} onClick={save}>
            정리하기
          </ButtonLoading>
        </>
      }
    >
      <SheetRadioList name="close-reason" options={CLOSE_REASONS} value={choice} onChange={setChoice} />
      {choice === '기타' && (
        <label className="flex flex-col gap-2">
          <span className="text-caption text-ink-sub">이유를 적어 주세요</span>
          <input
            value={text}
            onChange={(e) => setText(e.target.value)}
            maxLength={255}
            className="h-11 w-full rounded-input bg-surface-muted px-3 text-label text-ink outline-none focus:ring-2 focus:ring-woori-blue"
          />
        </label>
      )}
    </Sheet>
  )
}
