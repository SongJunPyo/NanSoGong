import { useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Button, Card, Divider, H2, KV, P, Pill } from '@/components/common/ui'
import { EmptyState } from '@/components/ui/empty-state'
import { Modal } from '@/components/ui/modal'
import { toast } from '@/components/ui/toast'
import { won } from '@/lib/format'
import { eulReul } from '@/features/purchase/channels'
import { arrivalText, manualLines, manualResultOverdue } from '@/features/purchase/suggestionModel'
import { ManualContactSheet, ManualResultSheet } from '@/features/purchase/components/ManualOrderSheets'
import { useCreateCheckout, useOrderQueues, useRemoveQueueLine } from '@/features/purchase/suggestionQueries'
import { ButtonLoading } from '@/components/ui/loading'
import { useMallConnections } from '@/features/integration/mallConnectQueries'
import { useBackToList } from '@/features/purchase/useBackToList'

const MALL_SETTINGS = '/settings/integrations/malls'

/**
 * 24-3 쇼핑몰별 주문 대기 (#466 · #464, #457 결정 6) — 승인한 쇼핑몰 품목을 쇼핑몰마다 모아 두었다가 주문서 하나로 보낸다
 *   품목 빼기: [주문서 만들기] 전에만. 뺀 품목은 입고 예정에서 빠지고 그 품목 제안은 반려로 끝난다 (서버)
 *   [주문서 만들기] (#408): 실행기에 주문서 명령을 보내고 결제 화면(24-4, ?order=)으로 간다. 쇼핑몰 미연결(409 MALL_AUTH_REQUIRED)이면 연결 화면으로
 *   쇼핑몰 연결(#465)이 안 됐으면 주문서를 만들 수 없으니 연결 화면으로 안내한다
 *   단골 가게(#423, orderMethod MANUAL): 승인한 품목이 가게별로 모인다. [연락하기](전화 · 문자) → [주문 결과 입력]으로 발주를 기록한다
 *     만든 지(createdAt) 24시간이 지나도 결과를 입력하지 않았으면 '결과 미입력'으로 바꿔 보여 준다 (알림 발송은 범위 밖)
 */
export default function OrderQueuePage() {
  const queues = useOrderQueues()
  const malls = useMallConnections()
  const remove = useRemoveQueueLine()
  const list = useBackToList()
  const [removing, setRemoving] = useState(null) // { queue, line }

  const confirmRemove = () =>
    remove.mutate(
      { purchaseOrderId: removing.queue.purchaseOrderId, lineId: removing.line.lineId },
      {
        onSuccess: () => toast(`${eulReul(removing.line.itemName)} 주문 대기에서 뺐어요`, { tone: 'info' }),
        onError: (error) => toast(error.message, { tone: 'error' }),
        onSettled: () => setRemoving(null),
      },
    )

  return (
    <Screen title="주문 대기" backTo={list.backTo}>
      {queues.isPending ? (
        <p role="status" className="py-10 text-center text-label text-ink-sub">주문 대기를 불러오고 있어요</p>
      ) : queues.isError ? (
        <EmptyState kind="error" description={queues.error.message} action={<Button onClick={() => queues.refetch()}>다시 시도</Button>} />
      ) : queues.data.length === 0 ? (
        <EmptyState
          kind="done"
          title="주문 대기 중인 품목이 없어요"
          description="발주 제안에서 쇼핑몰 · 단골 가게 후보를 승인하면 거래처마다 여기에 모여요."
          action={<Button onClick={list.goList}>검토 대기 보기</Button>}
        />
      ) : (
        <>
          <P>쇼핑몰은 [주문서 만들기]를 누르면 AI가 주문서를 채우고, 결제는 사장님이 쇼핑몰 화면에서 직접 해요. 단골 가게는 연락해서 주문한 뒤 결과를 입력해 주세요.</P>
          {queues.data.map((queue) => queue.orderMethod === 'MANUAL' ? (
            <ManualQueueCard key={queue.purchaseOrderId} queue={queue} onRemove={(line) => setRemoving({ queue, line })} />
          ) : (
            <QueueCard
              key={queue.purchaseOrderId}
              queue={queue}
              connectionKnown={malls.isSuccess}
              connection={queue.mallKey ? malls.data?.find((mall) => mall.mallKey === queue.mallKey) : null}
              onRemove={(line) => setRemoving({ queue, line })}
            />
          ))}
        </>
      )}

      <Modal
        open={Boolean(removing)}
        onOpenChange={(open) => !open && setRemoving(null)}
        title="이 품목을 뺄까요?"
        description={removing ? `${eulReul(removing.line.itemName)} 주문 대기에서 빼고 이 품목 발주 제안은 반려로 끝내요. 되돌릴 수 없어요.` : ''}
        confirmLabel="빼기"
        tone="danger"
        confirmLoading={remove.isPending}
        confirmLoadingText="빼고 있어요"
        onConfirm={confirmRemove}
      />
    </Screen>
  )
}

/** connectionKnown: 쇼핑몰 연결 목록을 다 불러왔을 때만 연결 여부를 판단한다 (불러오는 중 · 실패에 '연결 필요'를 띄우지 않는다) */
function QueueCard({ queue, connectionKnown, connection, onRemove }) {
  const showConnection = Boolean(queue.mallKey) && connectionKnown
  const needsConnect = showConnection && connection?.status !== 'CONNECTED'
  return (
    <Card>
      <div className="flex flex-wrap items-center gap-1.5">
        <H2>{queue.supplierName}</H2>
        {showConnection && (needsConnect ? <Pill tone="warn">{connection?.status === 'EXPIRED' ? '연결 만료' : '연결 필요'}</Pill> : <Pill tone="ok">연결됨</Pill>)}
      </div>
      <ul className="flex flex-col gap-3">
        {queue.lines.map((line) => (
          <li key={line.lineId} className="flex items-start gap-3">
            <div className="min-w-0 flex-1">
              <p className="text-label font-bold text-ink">{line.itemName}</p>
              <p className="truncate text-caption text-ink-sub">{line.productName}</p>
              <p className="num text-caption text-ink-sub">
                {won(Number(line.unitPrice))}원 × {Number(line.qty).toLocaleString('ko-KR')}개 = {won(Number(line.lineAmount))}원
              </p>
            </div>
            <button
              type="button"
              onClick={() => onRemove(line)}
              aria-label={`${line.itemName} 빼기`}
              className="min-h-11 shrink-0 rounded-lg px-3 text-label font-bold text-danger hover:bg-danger-bg"
            >
              빼기
            </button>
          </li>
        ))}
      </ul>
      <Divider />
      <KV label="상품 금액" value={`${won(Number(queue.itemsAmount))}원`} />
      <KV label="배송비 (최대)" value={`${won(Number(queue.shippingFee))}원`} />
      <div className="flex items-baseline justify-between">
        <span className="text-label font-bold text-ink">최대 결제 금액</span>
        <span className="num text-h2 font-bold text-woori-deep">{won(Number(queue.maxTotalAmount))}원</span>
      </div>
      <p className="text-caption text-ink-sub">{arrivalText(queue.expectedArrival)} · 주문서 총액이 이 금액을 넘으면 주문하지 않아요</p>
      {needsConnect ? (
        <>
          <P tone="ink">{queue.supplierName}에 난소공을 연결해야 AI가 주문서를 만들 수 있어요.</P>
          <Button to={MALL_SETTINGS}>{queue.supplierName} 연결하기</Button>
        </>
      ) : (
        <CheckoutButton queue={queue} />
      )}
    </Card>
  )
}

/**
 * 단골 가게 주문 대기 (#423): 연락 · 결과 입력이 남은 승인 품목. 단가를 모르는 줄이 있으면 금액 합계 대신 확인된 금액만 보여 준다
 */
function ManualQueueCard({ queue, onRemove }) {
  const [step, setStep] = useState(null) // 'contact' | 'result'
  const lines = manualLines(queue)
  const allPriced = queue.itemsAmount !== null && queue.itemsAmount !== undefined
  const overdue = manualResultOverdue(queue)
  return (
    <Card>
      <div className="flex flex-wrap items-center gap-1.5">
        <H2>{queue.supplierName}</H2>
        <Pill tone="warn">{overdue ? '결과 미입력' : '연락 · 결과 입력 필요'}</Pill>
      </div>
      {overdue && <P small>승인한 지 하루가 지났어요. 주문했다면 결과를 입력하고, 안 했다면 연락하거나 품목을 빼 주세요.</P>}
      <ul className="flex flex-col gap-3">
        {queue.lines.map((line) => (
          <li key={line.lineId} className="flex items-start gap-3">
            <div className="min-w-0 flex-1">
              <p className="text-label font-bold text-ink">{line.itemName}</p>
              <p className="num text-caption text-ink-sub">
                {Number(line.qty).toLocaleString('ko-KR')}
                {line.purchaseUnit || '개'}
                {line.unitPrice === null || line.unitPrice === undefined ? ' · 단가 미정' : ` · 예상 ${won(Number(line.lineAmount))}원`}
              </p>
            </div>
            <button
              type="button"
              onClick={() => onRemove(line)}
              aria-label={`${line.itemName} 빼기`}
              className="min-h-11 shrink-0 rounded-lg px-3 text-label font-bold text-danger hover:bg-danger-bg"
            >
              빼기
            </button>
          </li>
        ))}
      </ul>
      <Divider />
      {allPriced ? (
        <KV label="예상 금액" value={`${won(Number(queue.itemsAmount))}원`} />
      ) : (
        <KV label="확인된 예상 금액" value={`${won(Number(queue.pricedAmount ?? 0))}원 · 일부 단가 미정`} />
      )}
      <p className="text-caption text-ink-sub">{arrivalText(queue.expectedArrival)} · 실제 금액은 주문 뒤 입력해요</p>
      <Button onClick={() => setStep('contact')}>{queue.supplierName}에 연락하기</Button>
      <Button variant="outline" onClick={() => setStep('result')}>
        주문 결과 입력
      </Button>
      <ManualContactSheet
        open={step === 'contact'}
        supplierName={queue.supplierName}
        contact={queue.supplierContact}
        lines={lines}
        onClose={() => setStep(null)}
        onResult={() => setStep('result')}
      />
      <ManualResultSheet
        open={step === 'result'}
        purchaseOrderId={queue.purchaseOrderId}
        supplierName={queue.supplierName}
        lines={lines}
        onClose={() => setStep(null)}
        onDone={() => setStep(null)}
      />
    </Card>
  )
}

/** [주문서 만들기] — 누르면 실행기에 주문서 명령을 보내고 그 발주의 결제 화면으로 간다 */
function CheckoutButton({ queue }) {
  const navigate = useNavigate()
  const create = useCreateCheckout()
  const submit = () =>
    create.mutate(queue.purchaseOrderId, {
      onSuccess: () => navigate(`/orders/checkout?order=${queue.purchaseOrderId}`),
      onError: (error) => {
        if (error.code === 'MALL_AUTH_REQUIRED') {
          toast(`${queue.supplierName} 연결이 필요해요`, { tone: 'info' })
          navigate(MALL_SETTINGS)
          return
        }
        toast(error.message, { tone: 'error' })
      },
    })
  return (
    <ButtonLoading loading={create.isPending} loadingText="주문서를 요청하고 있어요" onClick={submit}>
      주문서 만들기
    </ButtonLoading>
  )
}
