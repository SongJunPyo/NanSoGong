import { Link, useNavigate, useParams } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Button, Card, Eyebrow, H1, H2, KV, P, Stepper } from '@/components/common/ui'
import { DoneCheck } from '@/components/ui/agent-steps'
import { Spinner } from '@/components/ui/loading'
import { formatCashflowSyncedAt } from '@/utils/format'
import { useCouponPosSync, useCouponReadScope, useRetryPosSync } from '@/features/coupon/queries'
import { POS_SYNC_LABEL, POS_SYNC_STEPS, periodText, posSyncView } from '@/features/coupon/promotionModel'

/**
 * 16-1 · 16-2 POS 반영 결과 (UF-07 7 · 8, UF-20) — 주소의 id 는 쿠폰 번호. 서버 작업이 1분마다 등록 · 확인하고, 이 화면은 결과를 읽기만 한다.
 * 반영 대기 · 확인 중이면 5초마다 다시 읽는다. 실패(FAILED)만 같은 요청으로 다시 보낼 수 있다
 */
export default function PromotionResultPage() {
  const { id } = useParams()
  const { memberId, sessionEpoch, storeId } = useCouponReadScope()
  return (
    <Screen title="POS 반영 결과" backTo="/promotions">
      {!memberId || !storeId ? <Card><P>로그인하고 매장을 선택하면 결과를 볼 수 있어요.</P><Link to="/" className="font-bold text-woori-deep underline">홈으로</Link></Card>
        : <PosResult key={`${memberId}:${sessionEpoch}:${storeId}:${id}`} couponId={id} />}
    </Screen>
  )
}

function PosResult({ couponId }) {
  const query = useCouponPosSync(couponId)
  const retry = useRetryPosSync(couponId)
  const navigate = useNavigate()
  const sync = query.data

  if (query.isError && !sync)
    return (
      <Card tone="warn">
        <p role="alert" className="text-label text-danger">{query.error.message}</p>
        <Button variant="outline" onClick={() => query.refetch()} disabled={query.isFetching}>다시 불러오기</Button>
        <Button variant="text" to="/promotions">프로모션 목록으로</Button>
      </Card>
    )
  if (!sync) return <p role="status" className="py-8 text-center text-label text-ink-sub">POS 반영 결과를 불러오고 있어요…</p>

  const view = posSyncView(sync)
  // 등록을 마쳤으니 승인 화면들로 되돌아가지 않게 기록을 [… 홈, 혜택 성과] 로 만든다
  const goPerformance = () => {
    navigate('/', { replace: true })
    navigate('/sales/promotions')
  }

  return (
    <>
      <div className="flex flex-col items-center gap-2 pt-4 text-center">
        {view.kind === 'done' ? <DoneCheck size={56} /> : view.kind === 'waiting' ? <Spinner size={40} /> : null}
        <Eyebrow tone={['failed', 'unsupported', 'manual'].includes(view.kind) ? 'warn' : undefined}>{sync.name}</Eyebrow>
        <H1>{view.title}</H1>
        {view.kind === 'waiting' && <p role="status" className="text-label text-ink-sub">화면을 닫아도 계속 진행돼요. 결과는 자동으로 새로 보여 드려요.</p>}
      </div>

      <Card tone="line" pad="px-3 py-5">
        <Stepper steps={POS_SYNC_STEPS} current={view.current} failAt={view.failAt} />
      </Card>

      <Card tone="line">
        <KV label="POS 반영" value={POS_SYNC_LABEL[sync.posSyncStatus] ?? sync.posSyncStatus} tone={view.kind === 'done' ? 'ok' : view.kind === 'waiting' ? 'sub' : 'warn'} />
        {sync.posCouponCode && <KV label="POS 쿠폰 번호" value={sync.posCouponCode} />}
        {sync.posSyncedAt && <KV label="반영 시각" value={formatCashflowSyncedAt(sync.posSyncedAt)} />}
        <KV label="운영 기간" value={periodText(sync)} />
        {sync.checkCount > 0 && <KV label="결과 확인" value={`${sync.checkCount}번 조회`} tone="sub" />}
        {sync.message && <P tone="ink" small>{sync.message}</P>}
      </Card>

      {view.kind === 'failed' && (
        <Card tone="line" gap="gap-2">
          <H2>다시 시도해도 괜찮아요</H2>
          <P small>POS에 등록되지 않은 것을 확인했어요. 승인한 조건 그대로, 같은 요청 번호로 다시 보내서 두 번 등록되지 않아요.</P>
          {retry.error && <p role="alert" className="text-label text-danger">{retry.error.message}</p>}
          <Button onClick={() => retry.mutate()} disabled={retry.isPending}>{retry.isPending ? '요청하는 중…' : '다시 시도'}</Button>
          <Button variant="outline" to="/settings/integrations">POS 연동 상태 확인</Button>
        </Card>
      )}
      {view.kind === 'unsupported' && (
        <Card tone="line" gap="gap-2">
          <H2>조건을 바꿔야 해요</H2>
          <P small>같은 조건으로는 다시 보내도 등록되지 않아요. POS가 지원하는 조건(예: 시간대 없이 · 메뉴별 할인)으로 새로 추천받아 승인해 주세요.</P>
          <Button to="/promotions">새로 추천받기</Button>
        </Card>
      )}
      {view.kind === 'manual' && (
        <Card tone="amber" gap="gap-2">
          <H2>POS에서 직접 확인해 주세요</H2>
          <P small>여러 번 확인했지만 POS가 응답하지 않아 등록 여부를 모르겠어요. 중복 등록을 막으려고 다시 보내지 않았어요. POS 관리 화면에서 이 쿠폰이 있는지 확인해 주세요.</P>
          <Button variant="outline" to="/settings/integrations">POS 연동 상태 확인</Button>
        </Card>
      )}

      {view.kind === 'done' && <Button onClick={goPerformance}>사용 현황 보기</Button>}
      <Button variant="outline" to="/promotions">프로모션 목록으로</Button>
      {view.kind === 'done' && <P tone="mute" small>사용 내역은 운영이 시작되면 매일 모아서 보여 드려요.</P>}
    </>
  )
}
