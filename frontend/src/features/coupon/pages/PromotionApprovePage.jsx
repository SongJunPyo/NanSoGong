import { useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { Screen } from '@/components/common/layout'
import { Button, ButtonRow, Card, Eyebrow, Field, H1, H2, KV, P, Pill } from '@/components/common/ui'
import { toast } from '@/components/ui/toast'
import { useCouponDecision, useCouponReadScope, useCouponSuggestion } from '@/features/coupon/queries'
import { useMenuNames } from '@/features/coupon/useMenuNames'
import {
  POS_SYNC_LABEL, SUGGESTION_STATUS_LABEL, benefitText, calculatedOf, canDecide, canHold, limitText, menuText, money, periodText, scheduleText,
} from '@/features/coupon/promotionModel'

const DONE_MESSAGE = { ON_HOLD: '추천을 보류했어요', REJECTED: '추천을 반려했어요' }

/** 16 발행 여부 결정 (UF-07 5) — 승인 · 보류 · 반려. 승인하면 쿠폰이 POS 반영 대기로 만들어진다 */
export default function PromotionApprovePage() {
  const { id } = useParams()
  const { memberId, sessionEpoch, storeId } = useCouponReadScope()
  return (
    <Screen title="발행 여부 결정">
      {!memberId || !storeId ? <Card><P>로그인하고 매장을 선택하면 결정할 수 있어요.</P><Link to="/" className="font-bold text-woori-deep underline">홈으로</Link></Card>
        : <PromotionApprove key={`${memberId}:${sessionEpoch}:${storeId}:${id}`} id={id} />}
    </Screen>
  )
}

export function PromotionApprove({ id, creation = false }) {
  const query = useCouponSuggestion(id)
  const decision = useCouponDecision(id)
  const menuNames = useMenuNames()
  const navigate = useNavigate()
  const [reason, setReason] = useState('')
  const s = query.data

  // 화면을 벗어나거나 매장이 바뀌면(key 로 다시 그림) 아래 콜백은 불리지 않는다
  // 이유 칸은 보류 · 반려에만 보낸다
  const decide = (value) => decision.mutate({ decision: value, reason: value === 'APPROVED' ? null : reason }, {
    onSuccess: (result) => {
      if (result.decision === 'APPROVED') return
      toast(DONE_MESSAGE[result.decision])
      navigate('/promotions', { replace: true })
    },
  })

  if (decision.data?.decision === 'APPROVED') return <Approved result={decision.data} creation={creation} />
  if (query.isError && !s)
    return (
      <Card tone="warn">
        <p role="alert" className="text-label text-danger">{query.error.message}</p>
        <Button variant="outline" onClick={() => query.refetch()} disabled={query.isFetching}>다시 불러오기</Button>
      </Card>
    )
  if (!s) return <p role="status" className="py-8 text-center text-label text-ink-sub">추천을 불러오고 있어요…</p>
  if (s.suggestionType !== 'COUPON' || !canDecide(s))
    return (
      <Card tone="line">
        <P>{s.suggestionType !== 'COUPON' ? '쿠폰 추천이 아니에요.' : `지금은 결정할 수 없는 추천이에요 (${SUGGESTION_STATUS_LABEL[s.status] ?? s.status}).`}</P>
        <Button variant="outline" to={`/promotions/${s.suggestionId}`}>추천 상세로</Button>
      </Card>
    )

  const payload = s.payload ?? {}
  const calculated = calculatedOf(s)
  const busy = decision.isPending
  return (
    <>
      <Eyebrow>최종 확인{s.status === 'ON_HOLD' && ' · 보류한 추천'}</Eyebrow>
      <H1>{'이 조건으로\n승인할까요?'}</H1>
      <Card>
        <KV label="쿠폰 이름" value={payload.name ?? s.title} />
        <KV label="적용 메뉴" value={menuText(payload.menuIds, menuNames)} />
        <KV label="할인 내용" value={benefitText(payload)} />
        <KV label="기간 · 시간" value={`${periodText(payload)} · ${scheduleText(payload)}`} />
        <KV label="발행 수량" value={limitText(payload)} />
        <KV label="최대 할인 부담" value={calculated ? money(calculated.maxDiscountAmount) : '확인 불가'} tone="deep" />
      </Card>
      <Card tone="line">
        <H2>승인하면</H2>
        <P tone="ink">지금 원가 · 예산 · 진행 중인 쿠폰으로 조건을 다시 검증한 뒤, 쿠폰을 POS 반영 대기로 만들어요. 검증에 실패하면 아무것도 저장하지 않아요.</P>
        <P tone="mute" small>승인하면 1분 안에 POS에 등록하고, 결과 화면에서 확인할 수 있어요. 보류 · 반려하면 POS 에 보내지 않아요.</P>
      </Card>
      <Field label="보류 · 반려 이유 (선택)" placeholder="예: 다음 주에 시즌 메뉴를 바꿀 예정이에요" value={reason}
        onChange={(e) => setReason(e.target.value)} maxLength={500} />
      {decision.error && (
        <p role="alert" className="text-label text-danger">
          {decision.error.message}{decision.error.status === 422 && ' 조건이 지금 기준에 맞지 않아요. 다시 추천받아 주세요.'}
        </p>
      )}
      <Button onClick={() => decide('APPROVED')} disabled={busy}>{busy ? '처리 중…' : creation ? '확인 · 쿠폰 생성' : '승인'}</Button>
      <ButtonRow>
        {canHold(s) && <Button variant="secondary" onClick={() => decide('ON_HOLD')} disabled={busy}>보류</Button>}
        <Button variant="secondary" onClick={() => decide('REJECTED')} disabled={busy}>반려</Button>
      </ButtonRow>
    </>
  )
}

function Approved({ result, creation = false }) {
  const coupon = result.coupon
  const navigate = useNavigate()
  // 승인 완료는 승인 응답으로만 그린다. 다시 들어오면 "결정할 수 없는 추천" 카드가 나오므로
  // 이 화면 기록을 바꿔치기해서, 다음 화면의 뒤로가기가 승인 전 화면(추천 상세 등)으로 가게 한다
  const go = (to) => () => navigate(to, { replace: true })
  return (
    <>
      <Eyebrow>승인 완료</Eyebrow>
      <H1>{'쿠폰을\n승인했어요'}</H1>
      <Card>
        <KV label="쿠폰 이름" value={coupon?.name ?? '확인 불가'} />
        <KV label="기간" value={coupon ? periodText(coupon) : '확인 불가'} />
        <div className="flex items-center justify-between gap-2">
          <span className="text-label text-ink-sub">POS 반영</span>
          <Pill tone={coupon?.posSyncStatus === 'SYNCED' ? 'ok' : 'amber'}>{POS_SYNC_LABEL[coupon?.posSyncStatus] ?? '확인 불가'}</Pill>
        </div>
      </Card>
      <P tone="mute" small>승인한 조건 그대로 1분 안에 POS에 등록해요. 결과 화면에서 진행을 볼 수 있어요.</P>
      {coupon?.couponId && <Button onClick={go(`/promotions/coupons/${coupon.couponId}`)}>POS 반영 결과 보기</Button>}
      <Button variant="outline" onClick={go('/sales/promotions')}>쿠폰 관리 보기</Button>
      {!creation && <Button variant="outline" onClick={go('/promotions')}>쿠폰 목록으로</Button>}
    </>
  )
}
