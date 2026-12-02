import { Link, useLocation, useNavigate, useParams } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Button, Card, Eyebrow, H1, H2, KV, P, Stepper } from '@/components/common/ui'
import { DoneCheck } from '@/components/ui/agent-steps'
import { Spinner } from '@/components/ui/loading'
import { useCouponPosSync, useCouponReadScope, useRecheckPosSync, useRetryPosSync } from '@/features/coupon/queries'
import { POS_SYNC_LABEL, POS_SYNC_STEPS, periodText, posSyncedAtText, posSyncView } from '@/features/coupon/promotionModel'

/**
 * 16-1 · 16-2 POS 반영 결과 (UF-07 7 · 8, UF-20) — 주소의 id 는 쿠폰 번호. 서버 작업이 1분마다 등록 · 확인하고, 이 화면은 결과를 읽기만 한다.
 * 반영 대기 · 확인 중이면 5초마다 다시 읽는다. 다시 보낼 만한 실패만 같은 요청으로 다시 보내고(재시도), 결과 확인 중이면 다시 확인할 수 있다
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
  const recheck = useRecheckPosSync(couponId)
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
        <Eyebrow tone={['failed', 'blocked', 'unsupported', 'manual'].includes(view.kind) ? 'warn' : undefined}>{sync.name}</Eyebrow>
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
      {/* 다시 확인을 누른 직후(조회 횟수 0, 다음 회차 전)에만 */}
      {recheck.isSuccess && sync.posSyncStatus === 'CHECKING' && sync.checkCount === 0 && (
        <p role="status" className="text-center text-label text-ink-sub">다음 확인 때 POS에 다시 물어볼게요.</p>
      )}

      <Card tone="line" pad="px-3 py-5">
        <Stepper steps={POS_SYNC_STEPS} current={view.current} failAt={view.failAt} />
      </Card>

      <Card tone="line">
        <KV label="POS 반영" value={POS_SYNC_LABEL[sync.posSyncStatus] ?? sync.posSyncStatus} tone={view.kind === 'done' ? 'ok' : view.kind === 'waiting' ? 'sub' : 'warn'} />
        {sync.posCouponCode && <KV label="POS 쿠폰 번호" value={sync.posCouponCode} />}
        {sync.posSyncedAt && <KV label="반영 시각" value={posSyncedAtText(sync.posSyncedAt)} />}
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
      {view.kind === 'manual' && (
        <Card tone="amber" gap="gap-2">
          <H2>POS에서 직접 확인해 주세요</H2>
          <P small>여러 번 확인했지만 POS가 응답하지 않아 등록 여부를 모르겠어요. 중복 등록을 막으려고 다시 보내지 않았어요. POS 관리 화면에서 이 쿠폰이 있는지 확인하거나, POS가 다시 응답하면 [다시 확인]을 눌러 주세요.</P>
          <RecheckButton recheck={recheck} />
          <Button variant="outline" to="/settings/integrations">POS 연동 상태 확인</Button>
        </Card>
      )}
      {view.kind === 'waiting' && sync.recheckable && sync.checkCount > 0 && (
        <Card tone="line" gap="gap-2">
          <P small>POS 응답이 늦어 같은 요청 번호로 등록 여부를 확인하고 있어요 ({sync.checkCount}번 확인). 확인 전에는 다시 보내지 않아요.</P>
          <RecheckButton recheck={recheck} variant="outline" />
        </Card>
      )}

      {view.kind === 'done' && <Button onClick={goPerformance}>사용 현황 보기</Button>}
      <Button variant="outline" to="/promotions">프로모션 목록으로</Button>
      {view.kind === 'done' && <P tone="mute" small>사용 내역은 운영이 시작되면 매일 모아서 보여 드려요.</P>}
    </>
  )
}

/** 다시 확인 (UF-20 4): 다음 회차에 POS 에 다시 조회한다. 실패하면 서버 문구 */
function RecheckButton({ recheck, variant = 'primary' }) {
  return (
    <>
      {recheck.error && <p role="alert" className="text-label text-danger">{recheck.error.message}</p>}
      <Button variant={variant} onClick={() => recheck.mutate()} disabled={recheck.isPending}>{recheck.isPending ? '요청하는 중…' : '다시 확인'}</Button>
    </>
  )
}
