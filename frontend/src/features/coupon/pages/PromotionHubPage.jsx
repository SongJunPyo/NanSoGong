import { useState } from 'react'
import { Link } from 'react-router-dom'
import { ChevronRight, Cloud, CloudRain, CloudSnow, RotateCw, SlidersHorizontal, Sun } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Button, Card, Eyebrow, H1, H2, KV, P, Pill } from '@/components/common/ui'
import { Sheet } from '@/components/ui/sheet'
import AiAnalysis from '@/components/common/AiAnalysis'
import WeatherAnalysis from '@/features/weather/components/WeatherAnalysis'
import { usePendingPromotions } from '@/features/coupon/queries'
import { useDemandByWeather, useStoreWeather } from '@/features/weather/queries'
import { weatherView } from '@/features/weather/weatherView'

// 추천 근거 (시연 값) — 홈 할 일에 있던 '비 오는 오후, 라떼 세트' 카드의 근거를 이 화면으로 옮겼다
const AFTERNOON = { before: 43, now: 32 } // 오후 주문 하루 평균 (그전 2주 → 최근 2주)
const WEATHER_ICON = { sun: [Sun, 'text-weather-sun'], rain: [CloudRain, 'text-weather-rain'], cloud: [Cloud, 'text-weather-cloud'], snow: [CloudSnow, 'text-weather-cloud'] }

// 이 화면을 이미 분석했으면 다시 들어와도(추천 상세 · 운영 설정에서 돌아올 때) 분석 과정을 또 보여 주지 않는다. 새로고침하면 다시
let analyzedOnce = false

/**
 * 14-0 프로모션 (UF-07) — 상단 '프로모션' 아이콘으로 연다
 *   ① 'AI가 프로모션을 추천하고 있어요' 4단계 분석 (매출 · 날씨 · 메뉴 원가 · 추천 정리) → ② 에이전트가 추천한 프로모션
 *   추천마다 근거(오후 주문 감소 · 날씨 예보)를 함께 보여 주고, 날씨 분석은 팝업으로 자세히 본다 (홈에 있던 날씨 제안을 옮김)
 *   추천 기준(목표 · 예산 · 제외 메뉴 · 시간대)을 바꾸는 운영 설정은 그다음
 * TODO API 가 생기면 추천 목록(승인 대기)과 분석 단계 상태를 서버에서 받는다. 지금은 목업 추천 1건
 */
export default function PromotionHubPage() {
  const recommendations = usePendingPromotions()
  const p = recommendations[0]
  // 날씨: 백엔드 날씨 API (매장 주소 · 기상청, 지금과 가장 가까운 시각 예보). 날씨별 판매 차이(demand)는 아직 시연 값
  const weather = useStoreWeather()
  const w = weatherView(weather.data?.forecast)
  const { data: demand } = useDemandByWeather()
  const [analyzing, setAnalyzing] = useState(!analyzedOnce)
  const [weatherOpen, setWeatherOpen] = useState(false)
  // 추천 상세(14) · 이전 홈 카드와 같은 숫자로 (−25.6% → −25%, 소수점 버림)
  const drop = Math.trunc(((AFTERNOON.now - AFTERNOON.before) / AFTERNOON.before) * 100)

  const steps = [
    { label: '매출 · 시간대 확인', detail: `오후 주문 하루 ${AFTERNOON.before}건 → ${AFTERNOON.now}건 (${drop}%)` },
    { label: '날씨 예보 확인', detail: w ? `기상청 · 지금 ${w.label} ${w.temp}${w.rain !== null ? ` · 강수확률 ${w.rain}%` : ''}` : weather.isError ? '날씨를 불러오지 못해 판매 자료로만 추천해요' : '기상청 예보를 불러오고 있어요' },
    { label: '메뉴 · 원가 확인', detail: `${p.menu} · 예상 마진율 ${p.margin}` },
    { label: '프로모션 추천 정리', detail: `할인 부담 최대 ${p.maxDiscount} · 운영 기준 안` },
  ]

  if (analyzing)
    return (
      <Screen title="프로모션">
        <AiAnalysis
          title="AI가 프로모션을 추천하고 있어요"
          state="solving"
          steps={steps}
          tick={650}
          onDone={() => { analyzedOnce = true; setAnalyzing(false) }}
        />
      </Screen>
    )

  return (
    <Screen title="프로모션">
      <Eyebrow>AI 추천 · 승인 대기 {recommendations.length}건</Eyebrow>
      <H1>{'에이전트가 추천한\n프로모션이에요'}</H1>

      {recommendations.map((rec) => (
        <Card key={rec.id} className="relative">
          <div className="flex items-start gap-2">
            <h2 className="text-h2 font-bold text-ink">
              {/* 카드 전체를 누르면 추천 상세로 (안쪽 버튼은 relative z-10 으로 따로 눌린다) */}
              <Link
                to={`/promotions/${rec.id}`}
                className="after:absolute after:inset-0 after:rounded-card focus-visible:outline-none focus-visible:after:ring-2 focus-visible:after:ring-woori-blue"
              >
                {rec.title.replace('\n', ' ')}
              </Link>
            </h2>
            <span className="ml-auto shrink-0">
              <Pill tone="amber">승인 대기</Pill>
            </span>
          </div>
          <KV label="혜택" value={rec.benefit} />
          <KV label="적용 메뉴" value={rec.menu} />
          <KV label="기간" value={rec.period} />
          <KV label="이용 시간" value={rec.time} />
          <KV label="최대 할인 부담" value={rec.maxDiscount} />
          <KV label="예상 마진율" value={rec.margin} tone="deep" />
          <span className="flex items-center gap-0.5 self-end text-label font-bold text-woori-deep">
            자세히 보고 결정 <ChevronRight size={16} aria-hidden="true" />
          </span>
        </Card>
      ))}

      {/* 추천 근거 — 매출 감소 + 날씨 예보 (홈 할 일에서 옮겨 왔다) */}
      <Card tone="line">
        <H2>왜 추천했나요?</H2>
        <KV label="오후 주문 (최근 2주)" value={`하루 ${AFTERNOON.now}건 (${drop}%)`} tone="warn" />
        <KV label="오후 주문 (그전 2주)" value={`하루 ${AFTERNOON.before}건`} />
        <button
          type="button"
          onClick={() => setWeatherOpen(true)}
          className="flex min-h-12 w-full items-center gap-3 rounded-input bg-woori-tint px-3 py-2.5 text-left hover:bg-woori-tint/70 focus-visible:outline-2 focus-visible:outline-woori-blue"
        >
          {(() => { const [Icon, color] = WEATHER_ICON[w?.kind] ?? WEATHER_ICON.cloud; return <Icon size={22} aria-hidden="true" className={`shrink-0 ${color}`} /> })()}
          <span className="min-w-0 flex-1">
            <span className="block text-label font-bold text-ink">
              {w ? `지금 ${w.label} ${w.temp}${w.rain !== null ? ` · 강수확률 ${w.rain}%` : ''}` : weather.isError ? '날씨를 불러오지 못했어요' : '날씨를 불러오고 있어요'}
            </span>
            <span className="block text-[13px] text-ink-sub">비 오는 날 따뜻한 라떼 +{demand.warmMore}잔 (최근 판매) · 날씨 분석 자세히</span>
          </span>
          <ChevronRight size={18} aria-hidden="true" className="shrink-0 text-woori-deep" />
        </button>
      </Card>

      <Card tone="line">
        <div className="flex items-center gap-2">
          <SlidersHorizontal size={18} aria-hidden="true" className="text-ink-sub" />
          <H2>추천 기준</H2>
        </div>
        <P tone="mute" small>
          목표 · 월 예산 · 제외 메뉴 · 제외 시간대를 바꾸면 다음 추천부터 반영돼요.
        </P>
        <Button variant="outline" to="/settings/promotion">
          프로모션 운영 설정
        </Button>
      </Card>

      <div className="flex flex-wrap items-center justify-between gap-2">
        <Button variant="text" to="/sales/promotions">
          진행 중 · 지난 혜택 성과 보기 ›
        </Button>
        <button type="button" onClick={() => setAnalyzing(true)} className="inline-flex min-h-11 items-center gap-1.5 rounded-lg px-2 text-label font-medium text-ink-sub hover:text-ink focus-visible:outline-2 focus-visible:outline-woori-blue">
          <RotateCw size={15} aria-hidden="true" />다시 분석
        </button>
      </div>

      <Sheet open={weatherOpen} onOpenChange={setWeatherOpen} title="날씨 데이터 기반 수요 예측" description="성수동 기준 · 기상청 예보">
        {/* 열 때마다 처음부터 분석 과정을 보여 준다 */}
        {weatherOpen && <WeatherAnalysis onNavigate={() => setWeatherOpen(false)} />}
      </Sheet>
    </Screen>
  )
}
