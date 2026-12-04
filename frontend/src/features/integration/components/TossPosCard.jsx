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
 * 연결된 연동에는 토스 POS 플러그인 키를 발급한다 (#393). 키는 발급 직후 창에서 한 번만 보여 주고, 다시 발급하면 전 키는 못 쓴다.
 */
export default function TossPosCard() {
  const integrations = usePosIntegrations()
  const action = usePosMenuActions()
  const navigate = useNavigate()
  const [merchantId, setMerchantId] = useState('')
  const [error, setError] = useState('')
  const [leaving, setLeaving] = useState(null)
  const [reissuing, setReissuing] = useState(null)
  const [issued, setIssued] = useState(null)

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

  const issueKey = async (entry) => {
    try {
      const result = await action.mutateAsync((api, storeId) => api.issuePluginKey(storeId, entry.integrationId))
      setReissuing(null)
      setIssued(result.pluginKey)
    } catch (err) { setReissuing(null); toast(err.message, { tone: 'error' }) }
  }
  const copyKey = async () => {
    try {
      await navigator.clipboard.writeText(issued)
      toast('플러그인 키를 복사했어요.')
    } catch { toast('복사하지 못했어요. 키를 직접 선택해 복사해 주세요.', { tone: 'error' }) }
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
              <KV label="POS 플러그인 키" value={entry.pluginKeyIssuedAt ? `발급함 (${time(entry.pluginKeyIssuedAt)})` : '발급 전'} />
              <ButtonRow>
                <Button variant="outline" to="/settings/integrations/pos-menus">POS 메뉴 연결</Button>
                <Button variant="outline" onClick={() => setLeaving(entry)}>연결 해제</Button>
              </ButtonRow>
              {entry.status === 'CONNECTED' && (
                <ButtonLoading variant="outline" loading={action.isPending && !reissuing && !leaving} loadingText="발급하는 중..."
                  onClick={() => (entry.pluginKeyIssuedAt ? setReissuing(entry) : issueKey(entry))}>
                  {entry.pluginKeyIssuedAt ? 'POS 플러그인 키 다시 발급' : 'POS 플러그인 키 발급'}
                </ButtonLoading>
              )}
            </Card>
          )
        })}
        <Modal open={Boolean(leaving)} onOpenChange={(open) => { if (!open) setLeaving(null) }} title="토스 POS 연결을 해제할까요?"
          description="새 판매와 POS 메뉴를 더 받지 않아요. 지금까지 받은 판매와 POS 메뉴 연결은 그대로 남고, 같은 가맹점 ID로 다시 연결할 수 있어요."
          confirmLabel="연결 해제" tone="danger" confirmLoading={action.isPending} confirmLoadingText="해제 중" onConfirm={disconnect} />
        <Modal open={Boolean(reissuing)} onOpenChange={(open) => { if (!open) setReissuing(null) }} title="플러그인 키를 다시 발급할까요?"
          description="지금 POS 플러그인에 넣어 둔 키는 바로 쓸 수 없게 돼요. 새 키를 POS 플러그인 설정에 다시 넣어야 쿠폰이 나와요."
          confirmLabel="다시 발급" confirmLoading={action.isPending} confirmLoadingText="발급 중" onConfirm={() => issueKey(reissuing)} />
        <Modal open={Boolean(issued)} onOpenChange={(open) => { if (!open) setIssued(null) }} title="POS 플러그인 키"
          description="토스 POS의 난소공 쿠폰 플러그인 설정에 이 키를 넣어 주세요. 창을 닫으면 다시 볼 수 없어요 (잃어버리면 다시 발급하면 돼요)."
          confirmLabel="복사하기" cancelLabel="닫기" onConfirm={copyKey}>
          <p className="break-all rounded-md bg-surface-muted p-3 font-mono text-label text-ink select-all">{issued}</p>
        </Modal>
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
