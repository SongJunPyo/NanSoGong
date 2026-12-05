import { useState } from 'react'
import { Button, Card, Eyebrow, H1, HeadRow, KV, P, Stepper } from '@/components/common/ui'
import { won } from '@/lib/format'
import { channelOf, directOrderPath, eunNeun } from '@/features/purchase/channels'
import ExternalOrderSheet from '@/features/purchase/components/ExternalOrderSheet'
import { Badge } from '@/components/ui/badge'
import { EmptyState } from '@/components/ui/empty-state'

/**
 * 26 발주 상세 — AI 발주 추천을 승인해서 만든 발주 한 건 (주소: /orders/o-rec-<품목 id>)
 *   앱에서 전송(api): 전송 → 배송 → 입고. 다음 할 일은 도착하면 입고 확인
 *   직접 주문(link, 쿠팡 등): 주문하기 시트 · 이미 주문했어요 → 26-1 직접 주문 등록으로 이어진다
 * @param order api/purchase.js 의 발주 (item = 승인할 때의 주문 조건 사본). 없으면 '찾을 수 없어요'
 */
export default function RecOrderDetail({ order }) {
  const [sheetOpen, setSheetOpen] = useState(false)

  // 목업 상태는 새로고침하면 처음으로 돌아가서 방금 만든 발주가 없어질 수 있다
  if (!order?.item) {
    return (
      <EmptyState
        kind="no-results"
        title="발주를 찾을 수 없어요"
        description="이미 정리됐거나 주소가 바뀌었어요. 발주 현황에서 다시 열어 주세요."
        action={<Button to="/orders">발주 현황 보기</Button>}
      />
    )
  }

  const { item } = order
  const channel = channelOf(item)
  const direct = channel.kind === 'api'
  const steps = direct ? ['전송', '배송', '입고 완료'] : ['승인', `${channel.label} 주문`, '배송', '입고 완료']
  const current = direct ? 0 : order.registered ? 2 : 1

  return (
    <>
      <Eyebrow>{`${order.approvedAt} 승인 · AI 발주 추천`}</Eyebrow>
      <H1>{order.title}</H1>
      <Card tone={!direct && !order.registered ? 'amber' : undefined}>
        <HeadRow title={item.supplier} size="text-base">
          <Badge>{order.status}</Badge>
        </HeadRow>
        <Stepper steps={steps} current={current} />
        <KV label={direct ? '앱에서 전송' : `${channel.label} · 직접 주문`} value={`${won(item.price)}원`} />
        <KV label="도착 예정" value={item.arrive} />
      </Card>

      {direct && (
        <>
          <P tone="mute" small>
            거래처에 주문을 보냈어요. 재고 화면에 '입고 예정'으로 보이고, 도착하면 입고 확인에서 받은 수량을 확인해요.
          </P>
          <Button variant="outline" to={`/receiving?order=${order.id}`}>
            입고 확인하기
          </Button>
        </>
      )}

      {!direct && !order.registered && (
        <>
          <P tone="ink">
            {eunNeun(channel.label)} 앱에서 대신 주문할 수 없어요. 주문하고 돌아와서 내역만 등록하면 재고에 '입고 예정'으로 잡혀요.
          </P>
          <Button onClick={() => setSheetOpen(true)}>{channel.label}에서 주문하기</Button>
          <Button variant="outline" to={directOrderPath(order.id, item)}>
            이미 주문했어요 · 내역 등록
          </Button>
          <ExternalOrderSheet open={sheetOpen} onClose={() => setSheetOpen(false)} orderId={order.id} item={item} />
        </>
      )}

      {!direct && order.registered && (
        <P tone="mute" small>
          주문 내역을 등록했어요. 도착하면 입고 확인에서 받은 수량을 확인해요.
        </P>
      )}

      <Button variant="secondary" to="/orders">
        발주 현황으로
      </Button>
    </>
  )
}
