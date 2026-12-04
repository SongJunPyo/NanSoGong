import { Link } from 'react-router-dom'
import { ChevronRight, Sparkles } from 'lucide-react'
import BenefitsTabs from '@/features/coupon/components/BenefitsTabs'
import { Screen } from '@/components/common/layout'
import { Button, Card, H2, KV, P, Pill } from '@/components/common/ui'
import AiThinking from '@/components/common/AiThinking'
import { AgentSteps } from '@/components/ui/agent-steps'
import ManualCouponCard from '@/features/coupon/components/ManualCouponCard'
import { useCouponReadScope, useCouponSuggest, useCouponSuggestions } from '@/features/coupon/queries'
import { useMenuNames } from '@/features/coupon/useMenuNames'
import {
  SUGGESTION_STATUS_LABEL, SUGGESTION_STATUS_TONE, benefitText, calculatedOf, issuesOf, isPrecheckHold, jobFailureMessage, jobSteps,
  marginText, menuText, money, periodText, scheduleText,
} from '@/features/coupon/promotionModel'

/**
 * 쿠폰 생성 (UF-07) — 하단 쿠폰 탭으로 연다
 *   결정 전 AI 쿠폰 추천(승인 대기 · 보완 필요 · 보류) 목록 + [AI 쿠폰 추천] (작업 진행은 서버 단계 그대로)
 * * 매장 · 로그인이 바뀌면 진행 중이던 작업 표시를 버리고 새로 그린다
 */
export default function PromotionHubPage() {
  const { memberId, sessionEpoch, storeId } = useCouponReadScope()
  return (
    <Screen title="쿠폰" back={false} tab wide>
      <BenefitsTabs />
      {!memberId ? <Card><P>로그인 후 쿠폰 추천을 볼 수 있어요.</P><Link to="/login" className="font-bold text-woori-deep underline">로그인하기</Link></Card>
        : !storeId ? <Card><P>쿠폰 추천을 볼 매장을 선택해 주세요.</P><Link to="/" className="font-bold text-woori-deep underline">홈에서 매장 선택</Link></Card>
          : <PromotionHub key={`${memberId}:${sessionEpoch}:${storeId}`} />}
    </Screen>
  )
}

function PromotionHub() {
  const list = useCouponSuggestions()
  const suggest = useCouponSuggest()
  const menuNames = useMenuNames()
  const suggestions = list.data?.content ?? []
  const pending = suggestions.filter((s) => s.status === 'PENDING').length

  return (
    <>
      <div className="flex flex-wrap items-baseline gap-x-4 gap-y-1"><h2 className="text-h1 font-bold text-ink">쿠폰 생성</h2><p className="text-caption text-ink-sub">AI 추천을 받거나 원하는 쿠폰을 직접 만들어 보세요.</p></div>
      <div className="flex items-center gap-3 rounded-card bg-woori-tint p-5 sm:p-6"><Sparkles size={23} className="shrink-0 text-woori-blue" aria-hidden="true" /><p className="text-label font-bold text-ink">매장에 맞는 쿠폰으로 손님의 다음 방문을 준비해요.</p></div>
      <div className="grid min-w-0 items-stretch gap-4 md:grid-cols-2">
        <div id="ai-benefit-recommendations" tabIndex={-1} className="flex scroll-mt-32 flex-col outline-none"><SuggestCard suggest={suggest} /></div>
        <ManualCouponCard />
      </div>
      <div className="mt-2 flex flex-wrap items-baseline justify-between gap-2"><h3 className="text-h2 font-bold text-ink">추천받은 쿠폰</h3><span className="text-caption text-ink-sub">승인 대기 {list.data ? `${pending}건` : '확인 중'}</span></div>

      {list.isError && (
        <Card tone="warn">
          <p role="alert" className="text-label text-danger">{list.error.message}{list.data && ' · 이전 조회 결과를 보여 주고 있어요.'}</p>
          <Button variant="outline" onClick={() => list.refetch()} disabled={list.isFetching}>다시 불러오기</Button>
        </Card>
      )}
      {!list.data && !list.isError && <p role="status" className="py-6 text-center text-label text-ink-sub">추천을 불러오고 있어요…</p>}
      {list.data && !suggestions.length && (
        <Card tone="line"><P tone="mute">아직 검토할 추천이 없어요. 위의 [AI 쿠폰 추천]으로 추천을 받아 보세요.</P></Card>
      )}
      {suggestions.map((s) => <SuggestionCard key={s.suggestionId} suggestion={s} menuNames={menuNames} />)}



    </>
  )
}

/** AI 쿠폰 추천 → 서버 작업 단계 → 결과 (새 추천은 목록에 다시 읽혀 들어온다) */
export function SuggestCard({ suggest }) {
  const { job, running, error, suggestionId } = suggest
  const finished = job && !running
  const failed = finished && job.status !== 'SUCCEEDED'
  return (
    <section className="flex h-full min-w-0 flex-col gap-3 rounded-card bg-surface-muted p-5 sm:p-6">
      <div className="flex items-center gap-2">
        <Sparkles size={18} aria-hidden="true" className="text-woori-blue" />
        <H2>{running ? 'AI가 쿠폰을 추천하고 있어요' : 'AI 쿠폰 추천'}</H2>
      </div>
      {!job && !running && !error && (
        <P tone="mute" small>최근 매출 · 시간대 · 메뉴 원가와 운영 설정으로 쿠폰 조건을 만들고, 마진 · 예산을 검증해서 추천해요. 결정 전 추천이 있으면 새 버전으로 바뀌어요.</P>
      )}
      {running && <div className="flex flex-col items-center gap-2 rounded-input bg-white py-4"><AiThinking state="composing" label="AI가 쿠폰을 추천하고 있어요" /><p className="text-caption text-ink-sub">매출·메뉴를 살펴보고 있어요. 잠시 기다려 주세요.</p></div>}
      {(running || job) && <details className="text-caption text-ink-sub"><summary className="min-h-8 cursor-pointer">추천 진행 상황</summary><AgentSteps steps={jobSteps(job ?? { status: 'PENDING' })} /></details>}
      {error && <p role="alert" className="text-label text-danger">{error.message}</p>}
      {failed && <p role="alert" className="text-label text-danger">{jobFailureMessage(job)}</p>}
      {finished && !failed && suggestionId && (
        <p role="status" className="text-label font-bold text-ink">
          추천이 도착했어요. <Link to={`/promotions/${suggestionId}`} className="text-woori-deep underline">바로 보기</Link>
        </p>
      )}
      <Button className="assistant-action mt-auto" onClick={() => suggest.start()} disabled={running}>{running ? '추천 만드는 중…' : job || error ? '다시 추천받기' : 'AI 쿠폰 추천'}</Button>
    </section>
  )
}

function SuggestionCard({ suggestion: s, menuNames }) {
  const payload = s.payload ?? {}
  const calculated = calculatedOf(s)
  const precheck = isPrecheckHold(s)
  const issues = issuesOf(s)
  return (
    <Card tone="line" className="relative">
      <div className="flex items-start gap-2">
        <h2 className="min-w-0 break-words text-h2 font-bold text-ink">
          {/* 카드 전체를 누르면 추천 상세로 */}
          <Link to={`/promotions/${s.suggestionId}`} className="after:absolute after:inset-0 after:rounded-card focus-visible:outline-none focus-visible:after:ring-2 focus-visible:after:ring-woori-blue">
            {precheck ? '추천 조건을 만들지 못했어요' : s.title}
          </Link>
        </h2>
        <span className="ml-auto shrink-0"><Pill tone={SUGGESTION_STATUS_TONE[s.status] ?? 'gray'}>{SUGGESTION_STATUS_LABEL[s.status] ?? s.status}</Pill></span>
      </div>
      {precheck ? (
        <ul className="list-disc pl-5 text-label text-ink-sub">{issues.map((issue) => <li key={issue.code + issue.message}>{issue.message}</li>)}</ul>
      ) : (
        <>
          <KV label="할인 내용" value={benefitText(payload)} />
          <KV label="적용 메뉴" value={menuText(payload.menuIds, menuNames)} />
          <KV label="기간" value={periodText(payload)} />
          <KV label="이용 시간" value={scheduleText(payload)} />
          <KV label="최대 할인 부담" value={calculated ? money(calculated.maxDiscountAmount) : '확인 불가'} />
          <KV label="예상 마진율" value={marginText(calculated)} tone="deep" />
          {s.status === 'NEEDS_FIX' && issues.length > 0 && <P tone="ink" small>보완 필요: {issues[0].message}{issues.length > 1 && ` 외 ${issues.length - 1}건`}</P>}
        </>
      )}
      <span className="flex items-center gap-0.5 self-end text-label font-bold text-woori-deep">
        자세히 보고 결정 <ChevronRight size={16} aria-hidden="true" />
      </span>
    </Card>
  )
}
