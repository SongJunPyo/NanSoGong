import { useEffect, useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { ChevronRight, RotateCw, X } from 'lucide-react'
import { Button, Card, Eyebrow, H1, H2, P, Pill } from '@/components/common/ui'
import AiThinking from '@/components/common/AiThinking'
import { toast } from '@/components/ui/toast'
import { useCouponRegenerate, useCouponSuggestion } from '@/features/coupon/queries'
import { useMenuNames } from '@/features/coupon/useMenuNames'
import {
  CHANGE_SOURCE_LABEL, REGENERATE_EXAMPLES, REGENERATE_MAX, SUGGESTION_STATUS_LABEL, SUGGESTION_STATUS_TONE, benefitText, budgetAfterText, calculatedOf, canDecide,
  isPrecheckHold, issuesOf, limitText, marginText, menuText, money, periodText, scheduleText,
  canRegenerate, jobFailureMessage, recommendationNotes,
} from '@/features/coupon/promotionModel'
import { canEdit } from '@/features/coupon/promotionEditModel'
import CouponRecommendationReason from './CouponRecommendationReason'

/** 추천 상세 페이지와 생성 팝업이 공유하는 결과. 팝업의 재추천은 같은 창에서 새 버전으로 바꾼다. */
export default function CouponRecommendationResult({ id, onSuggestionChange, onClose, renderContent = (content) => content }) {
  const [noticeHidden, setNoticeHidden] = useState(false)
  const query = useCouponSuggestion(id)
  const menuNames = useMenuNames()
  // 다시 추천은 이 단계에 둔다: 새 버전이 저장되면 이 추천은 대체됨(SUPERSEDED)이 되어 요청 칸이 사라지지만, 진행 · 이동은 계속돼야 한다
  // 다시 들어와도 진행 중인 다시 추천을 이어서 보여 준다 (다시 추천받을 수 있는 추천일 때만 찾는다)
  const regen = useCouponRegenerate(id, { findRunning: canRegenerate(query.data) })
  const navigate = useNavigate()
  useEffect(() => {
    if (!regen.suggestionId) return
    toast('요청을 반영한 새 추천이 도착했어요')
    if (onSuggestionChange) onSuggestionChange(regen.suggestionId)
    else navigate(`/promotions/${regen.suggestionId}`)
  }, [regen.suggestionId, onSuggestionChange, navigate])
  const s = query.data

  if (query.isError && !s)
    return renderContent(
      <Card tone="warn">
        <p role="alert" className="text-label text-danger">{query.error.message}</p>
        <Button variant="outline" onClick={() => query.refetch()} disabled={query.isFetching}>다시 불러오기</Button>
        <Button variant="text" to={onClose ? undefined : "/promotions"} onClick={onClose}>{onClose ? '닫기' : '쿠폰 목록으로'}</Button>
      </Card>
    )
  if (!s) return renderContent(<p role="status" className="py-8 text-center text-label text-ink-sub">추천을 불러오고 있어요…</p>)
  if (s.suggestionType !== 'COUPON')
    return renderContent(<Card tone="line"><P>쿠폰 추천이 아니에요.</P><Button variant="text" to={onClose ? undefined : "/promotions"} onClick={onClose}>{onClose ? '닫기' : '쿠폰 목록으로'}</Button></Card>)

  const payload = s.payload ?? {}
  const calculated = calculatedOf(s)
  const issues = issuesOf(s)
  const precheck = isPrecheckHold(s)
  const { reason, changeNotice } = recommendationNotes(s)

  return renderContent(
    <>
      {changeNotice && !noticeHidden && <div role="status" className="flex min-w-0 items-center gap-3 rounded-card bg-[#FDF6E2] px-4 py-3 text-caption text-warning sm:px-5">
        <p className="min-w-0 flex-1 leading-relaxed break-words">{changeNotice}</p>
        <button type="button" aria-label="재추천 변경 안내 닫기" onClick={() => setNoticeHidden(true)} className="grid size-8 shrink-0 cursor-pointer place-items-center rounded-full text-ink-sub hover:bg-white/60 focus-visible:outline-2 focus-visible:outline-woori-blue"><X size={18} aria-hidden="true" /></button>
      </div>}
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
        </Card>
      )}

      {!precheck && (
        <>
          {reason && (
            <CouponRecommendationReason suggestion={s} menuNames={menuNames} reason={reason} />
          )}
          <div className="grid min-w-0 items-start gap-4 lg:grid-cols-2">
          <section className="flex min-w-0 flex-col gap-3 rounded-card bg-surface-muted p-4 sm:p-5">
            <H2>쿠폰 정보</H2>
            <CouponInfoRow label="쿠폰 이름" value={payload.name ?? s.title} />
            <CouponInfoRow label="할인 내용" value={benefitText(payload)} />
            <CouponInfoRow label="적용 메뉴" value={menuText(payload.menuIds, menuNames)} />
            <CouponInfoRow label="이용 시간" value={scheduleText(payload)} />
            <CouponInfoRow label="기간" value={periodText(payload)} />
            <CouponInfoRow label="발행 수량" value={limitText(payload)} />
          </section>
          <section className="flex min-w-0 flex-col gap-3 rounded-card bg-surface-muted p-4 sm:p-5">
            <H2>검증한 손익</H2>
            <MenuProfitRows menus={calculated?.menus ?? []} menuNames={menuNames} />
            <CouponInfoRow label="최대 할인 부담" value={calculated ? money(calculated.maxDiscountAmount) : '확인 불가'} />
            <CouponInfoRow label="예상 마진율" value={marginText(calculated)} tone="deep" />
            <CouponInfoRow label="월 예산" value={budgetAfterText(s.evidence?.validation)} />
          </section>
          </div>
        </>
      )}

      {(canRegenerate(s) || regen.job || regen.running || regen.error) && <RegenerateCard regen={regen} open={canRegenerate(s)} />}
      {s.status === 'APPROVED' && <P tone="mute">승인한 추천이에요. POS 반영 상태는 쿠폰 관리에서 확인할 수 있어요.</P>}
      {s.status === 'REJECTED' && <P tone="mute">반려한 추천이에요. 새 추천은 쿠폰 화면에서 받을 수 있어요.</P>}
      {s.status === 'SUPERSEDED' && <P tone="mute">더 새로운 버전이 있어요. 쿠폰 화면에서 최신 추천을 확인해 주세요.</P>}
      <div className="flex flex-nowrap gap-1.5 border-t border-line pt-4 sm:gap-2">
        {canDecide(s) && <Button full={false} className="h-10! min-w-0 flex-1 px-2! text-[11px]! whitespace-nowrap sm:flex-none sm:px-4! sm:text-[13px]!" to={`/promotions/${s.suggestionId}/approve`}>발행 여부 결정</Button>}
        {/* AI 가 다시 추천하는 중에는 고친 버전이 곧 대체되므로 서버가 막는다(409) → 버튼을 끈다 */}
        {canEdit(s) && <Button full={false} className="h-10! min-w-0 flex-1 px-2! text-[11px]! whitespace-nowrap sm:flex-none sm:px-4! sm:text-[13px]!" variant="outline" to={regen.running ? undefined : `/promotions/${s.suggestionId}/edit`} disabled={regen.running}>조건 수정</Button>}
        <Button full={false} className="h-10! min-w-0 flex-1 px-2! text-[11px]! whitespace-nowrap sm:flex-none sm:px-4! sm:text-[13px]!" variant="outline" to={onClose ? undefined : "/benefits"} onClick={onClose}>{onClose ? '닫기' : '쿠폰 목록으로'}</Button>
      </div>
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
    <Card tone="line" pad="p-4 sm:p-5">
      <div className="flex items-center gap-2">
        <RotateCw size={18} aria-hidden="true" className="text-woori-blue" />
        <H2>{running ? 'AI가 요청을 반영해 다시 추천하고 있어요' : '바꿔서 다시 추천받기'}</H2>
      </div>
      {running && <AiThinking size={56} showLabel label="요청에 맞춰 쿠폰을 다시 추천하고 있어요." />}
      {error && <p role="alert" className="text-label text-danger">{error.message}</p>}
      {failed && <p role="alert" className="text-label text-danger">{jobFailureMessage(job)}</p>}
      {open && !running && (
        <>
          <p className="text-caption leading-relaxed text-ink-sub">바꾸고 싶은 점을 적어 주세요. 할인 상한·예산·제외 조건은 유지해요.</p>
          <div className="flex flex-wrap gap-1.5">
            {REGENERATE_EXAMPLES.map((example) => (
              <button key={example} type="button" onClick={() => setWish(example)}
                className="min-h-7 cursor-pointer rounded-chip bg-woori-tint px-2.5 py-1.5 text-[11px] font-medium text-woori-deep hover:bg-woori-tint/70 sm:text-[12px]">{example}</button>
            ))}
          </div>
          <label className="flex flex-col gap-1">
            <span className="sr-only">바꾸고 싶은 점</span>
            <textarea rows={2} maxLength={REGENERATE_MAX} value={wish} onChange={(e) => setWish(e.target.value)}
              placeholder="예: 주말 오후로 바꾸고 할인은 조금 줄여 주세요"
              className="w-full rounded-input bg-woori-tint/60 p-2.5 text-[12px] leading-relaxed text-ink outline-none placeholder:text-woori-deep/60 focus:ring-2 focus:ring-woori-blue sm:text-[13px]" />
            <span className="num self-end text-[10px] text-ink-mute">{wish.length}/{REGENERATE_MAX}</span>
          </label>
          <Button full={false} className="h-9! self-start px-3! text-[12px]! sm:text-[13px]!" onClick={() => regen.start(text)} disabled={!text}>이 요청으로 다시 추천받기</Button>
        </>
      )}
    </Card>
  )
}

function MenuProfitRows({ menus, menuNames }) {
  const [expanded, setExpanded] = useState(false)
  const line = (menu) => <span className="min-w-0 text-[12px] leading-relaxed text-ink"><strong>{menuNames[menu.menuId] ?? `메뉴 #${menu.menuId}`}</strong> <span className="num">{money(menu.price)} → {menu.couponPrice == null ? '판매가 이상 할인' : money(menu.couponPrice)} · 마진율 {menu.marginRate == null ? '확인 불가' : `${Number(menu.marginRate).toFixed(1)}%`}</span></span>
  return <div className="space-y-2">
    {menus[0] && (menus.length > 1 ? <button type="button" aria-expanded={expanded} aria-label={expanded ? '메뉴별 손익 접기' : `메뉴 ${menus.length}개 손익 펼치기`} onClick={() => setExpanded(!expanded)} className="flex w-full items-center justify-between gap-1 rounded-lg text-left focus-visible:outline-2 focus-visible:outline-woori-blue">{line(menus[0])}<ChevronRight size={17} aria-hidden="true" className={`shrink-0 text-woori-deep transition-transform ${expanded ? 'rotate-90' : ''}`} /></button> : line(menus[0]))}
    {expanded && menus.slice(1).map((menu) => <div key={menu.menuId} className="border-t border-line pt-2">{line(menu)}</div>)}
  </div>
}

function CouponInfoRow({ label, value, tone = 'ink' }) {
  return <div className="flex min-w-0 flex-wrap items-baseline justify-between gap-x-3 gap-y-1"><span className="shrink-0 text-caption text-ink-sub">{label}</span><span className={`num ml-auto min-w-0 max-w-full text-right text-caption font-bold [overflow-wrap:anywhere] sm:text-label ${tone === 'deep' ? 'text-woori-deep' : 'text-ink'}`}>{value}</span></div>
}
