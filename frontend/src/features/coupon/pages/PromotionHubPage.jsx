import { useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { Sparkles } from 'lucide-react'
import BenefitsTabs from '@/features/coupon/components/BenefitsTabs'
import { Screen } from '@/components/common/layout'
import { Button, Card, H2, P } from '@/components/common/ui'
import AiThinking from '@/components/common/AiThinking'
import { AgentSteps } from '@/components/ui/agent-steps'
import { ButtonLoading } from '@/components/ui/loading'
import ManualCouponCard from '@/features/coupon/components/ManualCouponCard'
import CouponSuggestionCard from '../components/CouponSuggestionCard'
import CouponRecommendationSheet from '../components/CouponRecommendationSheet'
import CouponRecommendationResult from '../components/CouponRecommendationResult'
import { useCouponReadScope, useCouponSuggest, useCouponSuggestions } from '@/features/coupon/queries'
import { useMenuNames } from '@/features/coupon/useMenuNames'
import {
  SUGGESTION_STATUS_LABEL, SUGGESTION_STATUS_TONE, benefitText, issuesOf, isPrecheckHold, jobFailureMessage, jobSteps, menuText, periodText,
} from '@/features/coupon/promotionModel'

const COMPLETE_MESSAGE = 'AI가 작업을 완료했어요\n아래 버튼을 눌러 확인해보세요'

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
      <div className="flex flex-wrap items-baseline gap-x-4 gap-y-1"><h2 className="text-h1 font-bold text-ink">쿠폰 생성</h2><p className="text-caption text-ink-sub">우리 매장에 맞는 쿠폰을 AI로 추천받아 보세요.</p></div>
      <div className="flex min-w-0 flex-col gap-3 sm:gap-4">
        <div id="ai-benefit-recommendations" tabIndex={-1} className="flex min-w-0 scroll-mt-32 flex-col outline-none"><SuggestCard suggest={suggest} /></div>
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
      <div className="grid min-w-0 grid-cols-2 items-stretch gap-3 sm:grid-cols-3 lg:grid-cols-4">{suggestions.map((s) => <SuggestionCard key={s.suggestionId} suggestion={s} menuNames={menuNames} />)}</div>



    </>
  )
}

/** AI 쿠폰 추천 → 서버 작업 단계 → 결과 (새 추천은 목록에 다시 읽혀 들어온다) */
export function SuggestCard({ suggest }) {
  const [open, setOpen] = useState(false)
  const [activeSuggestionId, setActiveSuggestionId] = useState(null)
  const actionRef = useRef(null)
  const { job, running, error, suggestionId } = suggest
  const finished = job && !running
  const failed = finished && job.status !== 'SUCCEEDED'
  const displayedId = activeSuggestionId ?? suggestionId
  const resultReady = finished && !failed && displayedId
  const waiting = suggest.starting || !job || job.status === 'PENDING'
  const showRecommendation = () => {
    setOpen(true)
    if (!running && !resultReady) {
      setActiveSuggestionId(null)
      suggest.start()
    }
  }
  const renderSheet = (content) => <CouponRecommendationSheet open={open} onOpenChange={setOpen} completed={Boolean(resultReady)} contentKey={resultReady ? displayedId : 'progress'} onCloseAutoFocus={(event) => { if (actionRef.current) { event.preventDefault(); actionRef.current.focus() } }}>
    <div className="flex flex-col gap-5 py-2">{content}</div>
  </CouponRecommendationSheet>
  return (
    <>
    <section className="flex h-full min-w-0 flex-col gap-3 rounded-card border border-woori-blue/30 bg-woori-tint p-3 shadow-sm sm:p-6">
      <div className="flex items-start gap-1.5 sm:items-center sm:gap-2">
        <svg width={26} height={26} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth={2} strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" className="shrink-0 text-woori-blue">
          <path d="M2 9a3 3 0 0 1 0 6v2a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2v-2a3 3 0 0 1 0-6V7a2 2 0 0 0-2-2H4a2 2 0 0 0-2 2Z" />
          <text x={12} y={14.5} fill="currentColor" stroke="none" textAnchor="middle" fontSize={7} fontWeight={800} fontFamily="inherit">AI</text>
        </svg>
        <H2 className="text-[16px]! leading-snug text-woori-deep! sm:text-[20px]!">AI 추천 맞춤형 쿠폰</H2>
      </div>
      <p className="text-[11px] leading-relaxed text-ink-sub sm:text-caption">매출·원가·운영 설정을 분석해 마진과 예산에 맞는 쿠폰을 추천해요. 결정 전인 기존 추천은 새 버전으로 바뀌어요.</p>
      {resultReady && !open && (
        <p role="status" className="text-label font-bold whitespace-pre-line text-ink">
          {COMPLETE_MESSAGE}
        </p>
      )}
      <button ref={actionRef} type="button" onClick={showRecommendation} aria-haspopup="dialog" aria-expanded={open} className="assistant-action mt-auto inline-flex min-h-8 max-w-full shrink-0 cursor-pointer items-center gap-1 self-start rounded-lg bg-white px-2 text-[11px] font-bold whitespace-nowrap text-woori-deep shadow-sm transition hover:bg-woori-deep hover:text-white focus-visible:outline-2 focus-visible:outline-woori-blue active:scale-[0.98] sm:px-2.5 sm:text-caption"><Sparkles size={13} aria-hidden="true" />{!running && !resultReady && (job || error) ? '다시 추천받기' : 'AI 쿠폰 추천'}</button>
    </section>
    {/* 결과의 재추천 조회는 닫힌 팝업 밖에서도 유지한다. 새 버전도 같은 팝업에서 표시한다. */}
    {resultReady ? <CouponRecommendationResult key={displayedId} id={displayedId} onSuggestionChange={setActiveSuggestionId} onClose={() => setOpen(false)} renderContent={renderSheet} />
      : renderSheet(<>
        {running && <>
          <ButtonLoading loading loadingText={waiting ? 'AI 작업을 기다리는 중…' : '쿠폰을 추천하고 있어요…'} />
          <div className="flex justify-center py-3"><AiThinking state={waiting ? 'working' : 'composing'} size={64} showLabel label="매출·메뉴를 살펴보고 있어요. 잠시 기다려 주세요." className="text-center" /></div>
        </>}
        {running && <details className="text-caption text-ink-sub"><summary className="min-h-8 cursor-pointer">진행 상황</summary><AgentSteps steps={jobSteps(job ?? { status: 'PENDING' })} /></details>}
        {error && <p role="alert" className="text-label text-danger">{error.message}</p>}
        {failed && <p role="alert" className="text-label text-danger">{jobFailureMessage(job)}</p>}
        {!running && <Button onClick={() => suggest.start()}>다시 추천받기</Button>}
      </>)}
    </>
  )
}

export function SuggestionCard({ suggestion: s, menuNames }) {
  const payload = s.payload ?? {}
  const precheck = isPrecheckHold(s)
  const issues = issuesOf(s)
  return <CouponSuggestionCard
    to={`/promotions/${s.suggestionId}`}
    title={precheck ? '추천 조건 확인 필요' : payload.name ?? s.title}
    discount={precheck ? '보완 후 추천받아 주세요' : benefitText(payload)}
    status={SUGGESTION_STATUS_LABEL[s.status] ?? s.status}
    statusTone={SUGGESTION_STATUS_TONE[s.status] ?? 'gray'}
    dates={precheck ? null : periodText(payload)}
    reason={precheck ? issues.map((issue) => issue.message).join(' · ') : payload.reason || s.summary || menuText(payload.menuIds, menuNames)}
  />
}
