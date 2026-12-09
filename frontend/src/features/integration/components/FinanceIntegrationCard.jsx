import { Button, Card, HeadRow, KV, P, Pill } from '@/components/common/ui'
import { SkeletonCard } from '@/components/ui/loading'
import { useFinanceIntegrations } from '@/features/integration/posMenuQueries'
import { formatCashflowSyncedAt } from '@/utils/format'

const STATUS = {
  CONNECTED: { label: '연결됨', tone: 'ok' },
  ERROR: { label: '오류', tone: 'warn' },
  EXPIRED: { label: '인증 만료', tone: 'amber' },
}
const TITLE = '금융 연동 (마이데이터)'
const UNKNOWN_NOTE = '입출금은 ‘없음’이 아니라 ‘확인 불가’로 표시돼요. 매출 조회와 직접 입력한 비용 분석은 계속 쓸 수 있어요.'

/**
 * 설정 > POS 서비스 연동의 금융 카드. 서버의 금융 연동(OPEN_BANKING) 상태를 그대로 보여 준다.
 * 앱에서 금융을 연결 · 다시 연결하는 기능은 없어서 버튼을 두지 않는다 (실제 은행 연동은 domain.md#현재-범위-밖)
 */
export default function FinanceIntegrationCard() {
  const integrations = useFinanceIntegrations()

  if (integrations.isPending) return <SkeletonCard lines={2} />
  if (integrations.error) {
    return (
      <Card tone="warn">
        <HeadRow title={TITLE} size="text-base" />
        <p role="alert" className="text-label text-danger">{integrations.error.message}</p>
        <Button variant="outline" onClick={() => integrations.refetch()}>다시 불러오기</Button>
      </Card>
    )
  }

  const active = integrations.data.filter((entry) => entry.status !== 'DISCONNECTED')
  if (active.length === 0) {
    return (
      <Card>
        <HeadRow title={TITLE} size="text-base"><Pill tone="gray">미연결</Pill></HeadRow>
        <P>{UNKNOWN_NOTE}</P>
      </Card>
    )
  }

  return active.map((entry) => {
    const state = STATUS[entry.status] ?? STATUS.ERROR
    return (
      <Card key={entry.integrationId}>
        <HeadRow title={TITLE} size="text-base"><Pill tone={state.tone}>{state.label}</Pill></HeadRow>
        <KV label="마지막 수신" value={formatCashflowSyncedAt(entry.lastSyncedAt)} />
        {entry.status !== 'CONNECTED' && <P>{`마지막 수신 뒤 ${UNKNOWN_NOTE}`}</P>}
      </Card>
    )
  })
}
