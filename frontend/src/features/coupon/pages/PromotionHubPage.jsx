import { useState } from 'react'
import { Link } from 'react-router-dom'
import { ChevronRight, Cloud, CloudRain, CloudSnow, RotateCw, SlidersHorizontal, Sparkles, Sun } from 'lucide-react'
import BenefitsTabs from '@/features/coupon/components/BenefitsTabs'
import { Screen } from '@/components/common/layout'
import { Button, Card, Eyebrow, H1, H2, KV, P, Pill } from '@/components/common/ui'
import { AgentSteps } from '@/components/ui/agent-steps'
import { Sheet } from '@/components/ui/sheet'
import WeatherAnalysis from '@/features/weather/components/WeatherAnalysis'
import { useCouponReadScope, useCouponSuggest, useCouponSuggestions } from '@/features/coupon/queries'
import { useMenuNames } from '@/features/coupon/useMenuNames'
import {
  SUGGESTION_STATUS_LABEL, SUGGESTION_STATUS_TONE, benefitText, calculatedOf, issuesOf, isPrecheckHold, jobFailureMessage, jobSteps,
  marginText, menuText, money, periodText, scheduleText,
} from '@/features/coupon/promotionModel'
import { useWeatherNow } from '@/features/weather/queries'
import { weatherSummary } from '@/utils/weather'

const WEATHER_ICON = { sun: [Sun, 'text-weather-sun'], rain: [CloudRain, 'text-weather-rain'], cloud: [Cloud, 'text-weather-cloud'], snow: [CloudSnow, 'text-weather-cloud'] }

/**
 * 혜택 만들기 (UF-07) — 하단 혜택 탭으로 연다
 *   결정 전 AI 쿠폰 추천(승인 대기 · 보완 필요 · 보류) 목록 + [AI 추천 받기] (작업 진행은 서버 단계 그대로)
 *   추천 기준(목표 · 예산 · 제외 메뉴 · 시간대)을 바꾸는 운영 설정은 그다음
 * 매장 · 로그인이 바뀌면 진행 중이던 작업 표시를 버리고 새로 그린다
 */
export default function PromotionHubPage() {
  const { memberId, sessionEpoch, storeId } = useCouponReadScope()
  return (
    <Screen title="혜택" back={false} tab wide compact>
      <BenefitsTabs />
      {!memberId ? <Card><P>로그인 후 프로모션 추천을 볼 수 있어요.</P><Link to="/login" className="font-bold text-woori-deep underline">로그인하기</Link></Card>
        : !storeId ? <Card><P>프로모션 추천을 볼 매장을 선택해 주세요.</P><Link to="/" className="font-bold text-woori-deep underline">홈에서 매장 선택</Link></Card>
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
      <Eyebrow>AI 추천 · 승인 대기 {list.data ? `${pending}건` : '확인 중'}</Eyebrow>
      <H1>{'에이전트가 추천한\n프로모션이에요'}</H1>

      <div id="ai-benefit-recommendations" tabIndex={-1} className="scroll-mt-32 outline-none"><SuggestCard suggest={suggest} /></div>

      {list.isError && (
        <Card tone="warn">
          <p role="alert" className="text-label text-danger">{list.error.message}{list.data && ' · 이전 조회 결과를 보여 주고 있어요.'}</p>
          <Button variant="outline" onClick={() => list.refetch()} disabled={list.isFetching}>다시 불러오기</Button>
        </Card>
      )}
      {!list.data && !list.isError && <p role="status" className="py-6 text-center text-label text-ink-sub">추천을 불러오고 있어요…</p>}
      {list.data && !suggestions.length && (
        <Card tone="line"><P tone="mute">아직 검토할 추천이 없어요. 위의 [AI 추천 받기]로 추천을 받아 보세요.</P></Card>
      )}
      {suggestions.map((s) => <SuggestionCard key={s.suggestionId} suggestion={s} menuNames={menuNames} />)}

      <WeatherCard />

      <Card tone="line">
        <div className="flex items-center gap-2">
          <SlidersHorizontal size={18} aria-hidden="true" className="text-ink-sub" />
          <H2>추천 기준</H2>
        </div>
        <P tone="mute" small>목표 · 월 예산 · 제외 메뉴 · 제외 시간대를 바꾸면 다음 추천부터 반영돼요.</P>
        <Button variant="outline" to="/settings/promotion">프로모션 운영 설정</Button>
      </Card>

      <div className="flex flex-wrap items-center justify-between gap-2">
        <Button variant="text" to="/benefits/performance">진행 중 · 지난 혜택 성과 보기 ›</Button>
        <button type="button" disabled={list.isFetching} onClick={() => list.refetch()} className="inline-flex min-h-11 items-center gap-1.5 rounded-lg px-2 text-label font-medium text-ink-sub hover:text-ink focus-visible:outline-2 focus-visible:outline-woori-blue disabled:opacity-50">
          <RotateCw size={15} aria-hidden="true" />{list.isFetching ? '새로고침 중…' : '목록 새로고침'}
        </button>
      </div>
    </>
  )
}

/** AI 추천 받기 → 서버 작업 단계 → 결과 (새 추천은 목록에 다시 읽혀 들어온다) */
function SuggestCard({ suggest }) {
  const { job, running, error, suggestionId } = suggest
  const finished = job && !running
  const failed = finished && job.status !== 'SUCCEEDED'
  return (
    <Card tone="line">
      <div className="flex items-center gap-2">
        <Sparkles size={18} aria-hidden="true" className="text-woori-blue" />
        <H2>{running ? 'AI가 프로모션을 추천하고 있어요' : 'AI 추천 받기'}</H2>
      </div>
      {!job && !running && !error && (
        <P tone="mute" small>최근 매출 · 시간대 · 메뉴 원가와 운영 설정으로 쿠폰 조건을 만들고, 마진 · 예산을 검증해서 추천해요. 결정 전 추천이 있으면 새 버전으로 바뀌어요.</P>
      )}
      {(running || job) && <AgentSteps steps={jobSteps(job ?? { status: 'PENDING' })} />}
      {error && <p role="alert" className="text-label text-danger">{error.message}</p>}
      {failed && <p role="alert" className="text-label text-danger">{jobFailureMessage(job)}</p>}
      {finished && !failed && suggestionId && (
        <p role="status" className="text-label font-bold text-ink">
          추천이 도착했어요. <Link to={`/promotions/${suggestionId}`} className="text-woori-deep underline">바로 보기</Link>
        </p>
      )}
      <Button className="assistant-action" onClick={() => suggest.start()} disabled={running}>{running ? '추천 만드는 중…' : job || error ? '다시 추천받기' : 'AI 추천 받기'}</Button>
    </Card>
  )
}

function SuggestionCard({ suggestion: s, menuNames }) {
  const payload = s.payload ?? {}
  const calculated = calculatedOf(s)
  const precheck = isPrecheckHold(s)
  const issues = issuesOf(s)
  return (
    <Card className="relative">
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
          <KV label="혜택" value={benefitText(payload)} />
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

/** 날씨는 참고 정보 (쿠폰 추천의 입력이 아니다, ai.md 쿠폰 제안) */
function WeatherCard() {
  const weather = useWeatherNow()
  const { w } = weather
  const [open, setOpen] = useState(false)
  const [Icon, color] = WEATHER_ICON[w?.kind] ?? WEATHER_ICON.cloud
  return (
    <Card tone="line">
      <H2>오늘 날씨 (참고)</H2>
      <button
        type="button"
        onClick={() => setOpen(true)}
        className="flex min-h-12 w-full items-center gap-3 rounded-input bg-woori-tint px-3 py-2.5 text-left hover:bg-woori-tint/70 focus-visible:outline-2 focus-visible:outline-woori-blue"
      >
        <Icon size={22} aria-hidden="true" className={`shrink-0 ${color}`} />
        <span className="min-w-0 flex-1">
          <span className="block text-label font-bold text-ink">{w ? weatherSummary(w) : weather.isError ? '날씨를 불러오지 못했어요' : '날씨를 불러오고 있어요'}</span>
          <span className="block text-[13px] text-ink-sub">AI 쿠폰 추천은 날씨를 쓰지 않아요 · 날씨 분석 자세히</span>
        </span>
        <ChevronRight size={18} aria-hidden="true" className="shrink-0 text-woori-deep" />
      </button>
      <Sheet open={open} onOpenChange={setOpen} title="날씨 데이터 기반 수요 예측" description="매장 주소 기준 · 기상청 예보">
        {open && <WeatherAnalysis onNavigate={() => setOpen(false)} />}
      </Sheet>
    </Card>
  )
}
