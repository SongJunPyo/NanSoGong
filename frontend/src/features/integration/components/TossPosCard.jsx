import { useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { Button, ButtonRow, Card, Field, HeadRow, KV, P, Pill } from '@/components/common/ui'
import { ButtonLoading, SkeletonCard } from '@/components/ui/loading'
import { Modal } from '@/components/ui/modal'
import { toast } from '@/components/ui/toast'
import { usePosIntegrations, usePosMenuActions } from '@/features/integration/posMenuQueries'

const STATUS = {
  CONNECTED: { label: '연결됨', tone: 'ok' },
  ERROR: { label: '오류', tone: 'warn' },
  EXPIRED: { label: '만료', tone: 'amber' },
}
const time = (value) => (value ? value.slice(0, 16).replace('T', ' ') : '아직 없음')

/**
 * 설정 > 연동 관리의 토스 POS 카드 (UF-03 1 · 2 · 8단계, #351).
 * 해제하지 않은 토스 연동이 있으면 상태 · 해제, 없으면 가맹점 ID 를 넣어 연결한다.
 * 연결되면 POS 메뉴 연결 화면으로 이어 준다 (서버가 연결 직후 POS 메뉴를 한 번 불러온다).
 */
export default function TossPosCard() {
  const integrations = usePosIntegrations()
  const action = usePosMenuActions()
  const navigate = useNavigate()
  const [merchantId, setMerchantId] = useState('')
  const [error, setError] = useState('')
  const [leaving, setLeaving] = useState(null)

  if (integrations.isPending) return <SkeletonCard lines={3} />
  if (integrations.error) {
    return (
      <Card tone="warn">
        <p role="alert" className="text-label text-danger">{integrations.error.message}</p>
        <Button variant="outline" onClick={() => integrations.refetch()}>다시 불러오기</Button>
      </Card>
    )
  }

  const active = (integrations.data ?? []).filter((entry) => entry.status !== 'DISCONNECTED')
  const typed = merchantId.trim()
  const valid = /^[1-9][0-9]{0,17}$/.test(typed)

  const connect = async () => {
    if (!valid || action.isPending) return
    setError('')
    try {
      await action.mutateAsync((api, storeId) => api.connectTossPlace(storeId, typed))
      toast('토스 POS를 연결했어요. POS 메뉴를 앱 메뉴와 연결해 주세요.')
      navigate('/settings/integrations/pos-menus')
    } catch (err) { setError(err.message) }
  }
  const disconnect = async () => {
    try {
      await action.mutateAsync((api, storeId) => api.disconnectIntegration(storeId, leaving.integrationId))
      toast('토스 POS 연결을 해제했어요.')
      setLeaving(null)
    } catch (err) { setLeaving(null); toast(err.message, { tone: 'error' }) }
  }

  if (active.length > 0) {
    return (
      <>
        {active.map((entry) => {
          const state = STATUS[entry.status] ?? STATUS.ERROR
          return (
            <Card key={entry.integrationId}>
              <HeadRow title="토스 POS" size="text-base"><Pill tone={state.tone}>{state.label}</Pill></HeadRow>
              <KV label="가맹점 ID" value={entry.externalStoreId ?? '-'} />
              <KV label="최근 동기화" value={time(entry.lastSyncedAt)} />
              <ButtonRow>
                <Button variant="outline" to="/settings/integrations/pos-menus">POS 메뉴 연결</Button>
                <Button variant="outline" onClick={() => setLeaving(entry)}>연결 해제</Button>
              </ButtonRow>
            </Card>
          )
        })}
        <Modal open={Boolean(leaving)} onOpenChange={(open) => { if (!open) setLeaving(null) }} title="토스 POS 연결을 해제할까요?"
          description="새 판매와 POS 메뉴를 더 받지 않아요. 지금까지 받은 판매와 POS 메뉴 연결은 그대로 남고, 같은 가맹점 ID로 다시 연결할 수 있어요."
          confirmLabel="연결 해제" tone="danger" confirmLoading={action.isPending} confirmLoadingText="해제 중" onConfirm={disconnect} />
      </>
    )
  }

  return (
    <Card>
      <HeadRow title="토스 POS" size="text-base"><Pill tone="gray">미연결</Pill></HeadRow>
      <P>토스 POS에서 난소공 앱 사용을 켠 뒤 가맹점 ID를 넣어 주세요. POS 로그인에 쓰는 매장고유번호(10자리)와 다른 값이에요.</P>
      <Field label="가맹점 ID" placeholder="숫자만 입력" value={merchantId} maxLength={18}
        onChange={(event) => { setMerchantId(event.target.value.replace(/[^0-9]/g, '')); setError('') }} />
      {error && <p role="alert" className="text-caption text-danger">{error}</p>}
      <ButtonLoading loading={action.isPending} loadingText="토스에서 확인하는 중..." disabled={!valid} onClick={connect}>연결하기</ButtonLoading>
    </Card>
  )
}
