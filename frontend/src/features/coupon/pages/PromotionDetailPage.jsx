import { useEffect, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { RotateCw } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Button, Card, Eyebrow, H1, H2, KV, P, Pill } from '@/components/common/ui'
import { AgentSteps } from '@/components/ui/agent-steps'
import { toast } from '@/components/ui/toast'
import { useCouponReadScope, useCouponRegenerate, useCouponSuggestion } from '@/features/coupon/queries'
import { useMenuNames } from '@/features/coupon/useMenuNames'
import {
  CHANGE_SOURCE_LABEL, REGENERATE_EXAMPLES, REGENERATE_MAX, SETTINGS_ISSUES, SUGGESTION_STATUS_LABEL, SUGGESTION_STATUS_TONE, benefitText, budgetAfterText, calculatedOf, canDecide,
  isPrecheckHold, issuesOf, limitText, marginText, menuText, money, periodText, scheduleText,
  canRegenerate, jobFailureMessage, jobSteps,
} from '@/features/coupon/promotionModel'
import { canEdit } from '@/features/coupon/promotionEditModel'

/** 14 프로모션 추천 (UF-07 3) — 주소의 id 는 추천(제안) 번호 */
export default function PromotionDetailPage() {
  const { id } = useParams()
  const { memberId, sessionEpoch, storeId } = useCouponReadScope()
  return (
    <Screen title="프로모션 추천">
      {!memberId || !storeId ? <Card><P>로그인하고 매장을 선택하면 추천을 볼 수 있어요.</P><Link to="/" className="font-bold text-woori-deep underline">홈으로</Link></Card>
        : <PromotionDetail key={`${memberId}:${sessionEpoch}:${storeId}:${id}`} id={id} />}
    </Screen>
  )
}

function PromotionDetail({ id }) {
  const query = useCouponSuggestion(id)
  const menuNames = useMenuNames()
  // 다시 추천은 이 단계에 둔다: 새 버전이 저장되면 이 추천은 대체됨(SUPERSEDED)이 되어 요청 칸이 사라지지만, 진행 · 이동은 계속돼야 한다
  const regen = useCouponRegenerate(id)
  const navigate = useNavigate()
  useEffect(() => {
    if (!regen.suggestionId) return
    toast('요청을 반영한 새 추천이 도착했어요')
    navigate(`/promotions/${regen.suggestionId}`)
  }, [regen.suggestionId, navigate])
  const s = query.data

  if (query.isError && !s)
    return (
      <Card tone="warn">
        <p role="alert" className="text-label text-danger">{query.error.message}</p>
        <Button variant="outline" onClick={() => query.refetch()} disabled={query.isFetching}>다시 불러오기</Button>
        <Button variant="text" to="/promotions">프로모션 목록으로</Button>
      </Card>
    )
  if (!s) return <p role="status" className="py-8 text-center text-label text-ink-sub">추천을 불러오고 있어요…</p>
  if (s.suggestionType !== 'COUPON')
    return <Card tone="line"><P>프로모션 추천이 아니에요.</P><Button variant="text" to="/promotions">프로모션 목록으로</Button></Card>

  const payload = s.payload ?? {}
  const calculated = calculatedOf(s)
  const issues = issuesOf(s)
  const precheck = isPrecheckHold(s)
  const needsSettings = issues.some((issue) => SETTINGS_ISSUES.includes(issue.code))

  return (
    <>
      <div className="flex flex-wrap items-center gap-2">
        <Eyebrow>{CHANGE_SOURCE_LABEL[s.changeSource] ?? 'AI 추천'} · {s.version}번째 버전</Eyebrow>
        <Pill tone={SUGGESTION_STATUS_TONE[s.status] ?? 'gray'}>{SUGGESTION_STATUS_LABEL[s.status] ?? s.status}</Pill>
      </div>
      <H1>{precheck ? '추천 조건을 만들지 못했어요' : s.title}</H1>
      {query.isError && <p role="alert" className="text-label text-danger">{query.error.message} · 이전 조회 결과를 보여 주고 있어요.</p>}

      {issues.length > 0 && s.status === 'NEEDS_FIX' && (
        <Card tone="amber">
          <H2>보완이 필요해요</H2>
          <P tone="mute" small>{precheck ? '아래 항목을 해결해야 AI가 쿠폰 조건을 만들 수 있어요.' : '검증을 통과하지 못해 승인할 수 없어요. 아래 항목을 확인해 주세요.'}</P>
          <ul className="list-disc pl-5 text-label text-ink">{issues.map((issue) => <li key={issue.code + issue.message}>{issue.message}</li>)}</ul>
          {needsSettings && <Button variant="outline" to="/settings/promotion">프로모션 운영 설정</Button>}
        </Card>
      )}

      {!precheck && (
        <>
          {(payload.reason || s.summary) && (
            <Card>
              <H2>왜 이 프로모션인가요?</H2>
              <P tone="ink">{payload.reason || s.summary}</P>
            </Card>
          )}
          {s.changeReason && (
            <Card tone="line">
              <KV label={s.changeSource === 'REGENERATE_REQUESTED' ? '다시 추천 요청' : '수정 이유'} value={s.changeReason} />
            </Card>
          )}
          <Card>
            <H2>할인 조건</H2>
            <KV label="쿠폰 이름" value={payload.name ?? s.title} />
            <KV label="혜택" value={benefitText(payload)} />
            <KV label="적용 메뉴" value={menuText(payload.menuIds, menuNames)} />
            <KV label="이용 시간" value={scheduleText(payload)} />
            <KV label="기간" value={periodText(payload)} />
            <KV label="발행 수량" value={limitText(payload)} />
          </Card>
          <Card>
            <H2>검증한 손익</H2>
            {(calculated?.menus ?? []).map((menu) => (
              <KV key={menu.menuId} label={menuNames[menu.menuId] ?? `메뉴 #${menu.menuId}`}
                value={`${money(menu.price)} → ${menu.couponPrice == null ? '판매가 이상 할인' : money(menu.couponPrice)} · 마진율 ${menu.marginRate == null ? '확인 불가' : `${Number(menu.marginRate).toFixed(1)}%`}`} />
            ))}
            <KV label="최대 할인 부담" value={calculated ? money(calculated.maxDiscountAmount) : '확인 불가'} />
            <KV label="예상 마진율" value={marginText(calculated)} tone="deep" />
            <KV label="월 예산" value={budgetAfterText(s.evidence?.validation)} />
            <P tone="mute" small>추천을 만들 때 서버가 검증한 값이에요. 승인할 때 지금 원가 · 예산으로 다시 검증해요.</P>
          </Card>
        </>
      )}

      {(canRegenerate(s) || regen.job || regen.running || regen.error) && <RegenerateCard regen={regen} open={canRegenerate(s)} />}
      {canDecide(s) && <Button to={`/promotions/${s.suggestionId}/approve`}>발행 여부 결정</Button>}
      {canEdit(s) && <Button variant="outline" to={`/promotions/${s.suggestionId}/edit`}>조건 수정</Button>}
      {s.status === 'APPROVED' && <P tone="mute">승인한 추천이에요. POS 반영 상태는 혜택 성과에서 확인할 수 있어요.</P>}
      {s.status === 'REJECTED' && <P tone="mute">반려한 추천이에요. 새 추천은 프로모션 화면에서 받을 수 있어요.</P>}
      {s.status === 'SUPERSEDED' && <P tone="mute">더 새로운 버전이 있어요. 프로모션 화면에서 최신 추천을 확인해 주세요.</P>}
      <Button variant="outline" to="/promotions">프로모션 목록으로</Button>
    </>
  )
}

/**
 * 다시 추천 요청 (#195): 바꾸고 싶은 점을 적으면 AI 가 이 추천을 바탕으로 새 버전을 만든다.
 * 진행 단계는 서버 currentStep 그대로. 끝나면 위에서 새 추천으로 이동한다. 같은 업무로 AI 가 도는 중이면 서버 409 문구를 보여 준다
 */
function RegenerateCard({ regen, open }) {
  const [wish, setWish] = useState('')
  const { job, running, error } = regen
  const failed = job && !running && job.status !== 'SUCCEEDED'
  const text = wish.trim()
  return (
    <Card tone="line">
      <div className="flex items-center gap-2">
        <RotateCw size={18} aria-hidden="true" className="text-woori-blue" />
        <H2>{running ? 'AI가 요청을 반영해 다시 추천하고 있어요' : '바꿔서 다시 추천받기'}</H2>
      </div>
      {(running || job) && <AgentSteps steps={jobSteps(job ?? { status: 'PENDING' })} />}
      {error && <p role="alert" className="text-label text-danger">{error.message}</p>}
      {failed && <p role="alert" className="text-label text-danger">{jobFailureMessage(job)}</p>}
      {open && !running && (
        <>
          <P tone="mute" small>이 추천을 바탕으로 바꾸고 싶은 점을 적어 주세요. 할인 상한 · 예산 · 제외 메뉴 · 제외 시간대는 그대로 지켜요.</P>
          <div className="flex flex-wrap gap-2">
            {REGENERATE_EXAMPLES.map((example) => (
              <button key={example} type="button" onClick={() => setWish(example)}
                className="min-h-9 rounded-chip bg-surface-muted px-3.5 py-2 text-[13px] font-medium text-ink-sub hover:text-ink">{example}</button>
            ))}
          </div>
          <label className="flex flex-col gap-1">
            <span className="sr-only">바꾸고 싶은 점</span>
            <textarea rows={3} maxLength={REGENERATE_MAX} value={wish} onChange={(e) => setWish(e.target.value)}
              placeholder="예: 주말 오후로 바꾸고 할인은 조금 줄여 주세요"
              className="w-full rounded-input bg-surface-muted p-4 text-body text-ink outline-none focus:ring-2 focus:ring-woori-blue" />
            <span className="num self-end text-caption text-ink-mute">{wish.length}/{REGENERATE_MAX}</span>
          </label>
          <Button variant="outline" onClick={() => regen.start(text)} disabled={!text}>이 요청으로 다시 추천받기</Button>
        </>
      )}
    </Card>
  )
}
