import { useState } from 'react'
import { Button, ButtonRow, Card, HeadRow, KV, P, Pill } from '@/components/common/ui'
import { ButtonLoading, SkeletonCard } from '@/components/ui/loading'
import { Modal } from '@/components/ui/modal'
import { toast } from '@/components/ui/toast'
import { useMallConnectActions, useMallConnections } from '@/features/integration/mallConnectQueries'

const STATUS = {
  CONNECTED: { label: '연결됨', tone: 'ok' },
  EXPIRED: { label: '다시 연결 필요', tone: 'amber' },
  NOT_CONNECTED: { label: '연결 안 됨', tone: 'gray' },
}
const until = (value) => {
  if (!value) return ''
  const date = new Date(value)
  return `${date.getMonth() + 1}월 ${date.getDate()}일까지`
}

/**
 * 설정 > 연동 관리의 제휴 쇼핑몰 카드 (#465, "난소공과 연결하기").
 * [연결하기]를 누르면 쇼핑몰 허락 화면으로 이동하고, 허락하면 쇼핑몰이 /settings/integrations/malls/:mallKey/callback 으로 돌려보낸다.
 * 비밀번호는 난소공에 넣지 않는다. 연결이 만료되면 '다시 연결 필요'로 보여 준다 (AI 발주가 그 쇼핑몰에 주문서를 만들 수 없다).
 */
export default function MallConnectCards() {
  const malls = useMallConnections()
  const actions = useMallConnectActions()
  const [leaving, setLeaving] = useState(null)
  const [starting, setStarting] = useState(null)

  if (malls.isPending) return <SkeletonCard lines={3} />
  if (malls.error) {
    return (
      <Card tone="warn">
        <p role="alert" className="text-label text-danger">{malls.error.message}</p>
        <Button variant="outline" onClick={() => malls.refetch()}>다시 불러오기</Button>
      </Card>
    )
  }

  const start = async (mall) => {
    setStarting(mall.mallKey)
    try {
      const { authorizeUrl } = await actions.start.mutateAsync(mall.mallKey)
      window.location.assign(authorizeUrl)
    } catch (err) {
      setStarting(null)
      toast(err.message, { tone: 'error' })
    }
  }
  const disconnect = async () => {
    try {
      await actions.disconnect.mutateAsync(leaving.integrationId)
      toast(`${leaving.mallName} 연결을 끊었어요.`)
    } catch (err) {
      toast(err.message, { tone: 'error' })
    } finally {
      setLeaving(null)
    }
  }

  return (
    <>
      {(malls.data ?? []).map((mall) => {
        const state = STATUS[mall.status] ?? STATUS.NOT_CONNECTED
        const connected = mall.status === 'CONNECTED'
        return (
          <Card key={mall.mallKey}>
            <HeadRow title={mall.mallName} size="text-base"><Pill tone={state.tone}>{state.label}</Pill></HeadRow>
            {connected && <KV label="쇼핑몰 계정" value={`${mall.accountRef} · ${until(mall.tokenExpiresAt)}`} />}
            {mall.status === 'EXPIRED' && <P>연결이 만료됐어요. AI 발주를 하려면 다시 연결해 주세요.</P>}
            {mall.status === 'NOT_CONNECTED' && <P>연결하면 AI가 이 쇼핑몰에서 상품을 찾고 주문서를 만들어요. 결제는 사장님이 직접 해요.</P>}
            <ButtonRow>
              <ButtonLoading variant={connected ? 'outline' : undefined} loading={starting === mall.mallKey} loadingText="쇼핑몰로 이동하는 중..."
                disabled={Boolean(starting)} onClick={() => start(mall)}>
                {mall.status === 'NOT_CONNECTED' ? '연결하기' : '다시 연결'}
              </ButtonLoading>
              {mall.status !== 'NOT_CONNECTED' && (
                <Button variant="outline" onClick={() => setLeaving(mall)}>연결 끊기</Button>
              )}
            </ButtonRow>
          </Card>
        )
      })}
      <Modal open={Boolean(leaving)} onOpenChange={(open) => { if (!open) setLeaving(null) }}
        title={`${leaving?.mallName ?? '쇼핑몰'} 연결을 끊을까요?`}
        description="AI 발주가 이 쇼핑몰에 주문서를 만들 수 없어요. 언제든 다시 연결할 수 있어요."
        confirmLabel="연결 끊기" tone="danger" confirmLoading={actions.disconnect.isPending} confirmLoadingText="끊는 중" onConfirm={disconnect} />
    </>
  )
}
