import { Link, useLocation, useNavigate, useParams } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Button, Card, Eyebrow, H1, H2, KV, P, Stepper } from '@/components/common/ui'
import { DoneCheck } from '@/components/ui/agent-steps'
import { Spinner } from '@/components/ui/loading'
import { useCouponPosSync, useCouponReadScope, useRetryPosSync } from '@/features/coupon/queries'
import { POS_SYNC_LABEL, POS_SYNC_STEPS, periodText, posSyncedAtText, posSyncView } from '@/features/coupon/promotionModel'

/**
 * 16-1 · 16-2 POS 반영 결과 (UF-07 7 · 8, UF-20) — 주소의 id 는 쿠폰 번호. 서버 작업이 1분마다 보내기 전 조건을 확인하고,
 * 토스 POS 의 난소공 플러그인이 쿠폰을 받아 가면 반영 완료다 (#393). 이 화면은 결과를 읽기만 하고, 반영 대기면 5초마다 다시 읽는다.
 * 다시 보낼 만한 실패만 같은 요청으로 다시 보낸다(재시도)
 */
export default function PromotionResultPage() {
  const { id } = useParams()
  const { memberId, sessionEpoch, storeId } = useCouponReadScope()
  // 뒤로가기는 들어온 화면으로 (승인 완료 · 혜택 성과). 주소로 바로 열어 돌아갈 화면이 없으면 프로모션 목록으로
  const location = useLocation()
  return (
    <Screen title="POS 반영 결과" backTo={location.key === 'default' ? '/promotions' : undefined}>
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
        <Eyebrow tone={['failed', 'blocked', 'unsupported'].includes(view.kind) ? 'warn' : undefined}>{sync.name}</Eyebrow>
        <H1>{view.title}</H1>
        {view.kind === 'waiting' && !query.isError && <p role="status" className="text-label text-ink-sub">화면을 닫아도 계속 진행돼요. 결과는 자동으로 새로 보여 드려요.</p>}
      </div>

      {/* 갱신 중 조회가 실패하면 자동 갱신이 멈춘다 → 이전 결과임을 알리고 다시 불러오게 한다 (혜택 성과 QueryError 와 같은 방식) */}
      {query.isError && (
        <Card tone="warn" gap="gap-2">
          <p role="alert" className="text-label text-danger">{query.error.message} · 이전 조회 결과를 보여 주고 있어요. 자동 새로 고침이 멈췄어요.</p>
          <Button variant="outline" onClick={() => query.refetch()} disabled={query.isFetching}>{query.isFetching ? '불러오는 중…' : '다시 불러오기'}</Button>
        </Card>
      )}

      <Card tone="line" pad="px-3 py-5">
        <Stepper steps={POS_SYNC_STEPS} current={view.current} failAt={view.failAt} />
      </Card>

      <Card tone="line">
        <KV label="POS 반영" value={POS_SYNC_LABEL[sync.posSyncStatus] ?? sync.posSyncStatus} tone={view.kind === 'done' ? 'ok' : view.kind === 'waiting' ? 'sub' : 'warn'} />
        {sync.posCouponCode && <KV label="POS 쿠폰 번호" value={sync.posCouponCode} />}
        {sync.posSyncedAt && <KV label="반영 시각" value={posSyncedAtText(sync.posSyncedAt)} />}
        <KV label="운영 기간" value={periodText(sync)} />
        {sync.message && <P tone="ink" small>{sync.message}</P>}
      </Card>

      {view.kind === 'failed' && (
        <Card tone="line" gap="gap-2">
          <H2>다시 시도해도 괜찮아요</H2>
          <P small>승인한 조건 그대로 다시 확인한 뒤 POS로 보내요. 같은 요청이라 두 번 반영되지 않아요.</P>
          {retry.error && <p role="alert" className="text-label text-danger">{retry.error.message}</p>}
          <Button onClick={() => retry.mutate()} disabled={retry.isPending}>{retry.isPending ? '요청하는 중…' : '다시 시도'}</Button>
          <Button variant="outline" to="/settings/integrations">POS 연동 상태 확인</Button>
        </Card>
      )}
      {view.kind === 'blocked' && (
        <Card tone="line" gap="gap-2">
          <H2>새로 추천받아 주세요</H2>
          <P small>승인한 뒤 운영 기간이 지났거나 메뉴 · 원가 · 예산 같은 조건이 바뀌어서, 같은 조건으로 다시 보내도 등록되지 않아요. 지금 조건으로 새로 추천받아 승인해 주세요.</P>
          <Button to="/promotions">새로 추천받기</Button>
        </Card>
      )}
      {view.kind === 'unsupported' && (
        <Card tone="line" gap="gap-2">
          <H2>조건을 바꿔야 해요</H2>
          <P small>같은 조건으로는 다시 보내도 등록되지 않아요. POS가 지원하는 조건(예: 시간대 없이 · 메뉴별 할인)으로 새로 추천받아 승인해 주세요.</P>
          <Button to="/promotions">새로 추천받기</Button>
        </Card>
      )}
      {view.kind === 'waiting' && sync.executionStatus === 'CHECKING' && (
        <Card tone="line" gap="gap-2">
          <P small>토스 POS에 난소공 플러그인이 설치돼 있고, 설정 &gt; 연동 관리에서 발급한 플러그인 키를 플러그인 설정에 넣어 둬야 해요. POS를 켜거나 장바구니에 메뉴를 담으면 플러그인이 쿠폰을 받아 가요.</P>
          <Button variant="outline" to="/settings/integrations">POS 연동 상태 확인</Button>
        </Card>
      )}

      {view.kind === 'done' && <Button onClick={goPerformance}>사용 현황 보기</Button>}
      <Button variant="outline" to="/promotions">프로모션 목록으로</Button>
      {view.kind === 'done' && <P tone="mute" small>사용 내역은 운영이 시작되면 매일 모아서 보여 드려요.</P>}
    </>
  )
}
