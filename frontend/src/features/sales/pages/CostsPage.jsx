import { useMemo, useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { AlertTriangle, CalendarDays, ChevronRight, Info, Sparkles, TrendingDown, TrendingUp, Users } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Button, Card, H2, Pill } from '@/components/common/ui'
import { Sheet } from '@/components/ui/sheet'
import AiAnalysis from '@/components/common/AiAnalysis'
import { useCostForecast, useCosts, useSalesAnalytics } from '@/features/sales/queries'
import { forecastMonthEnd, formatSalesDate, salesInsights } from '@/features/sales/analytics'
import SalesForecastChart from '@/features/sales/components/SalesForecastChart'
import SalesTabs from '@/features/sales/components/SalesTabs'
import SalesProfitSection from '@/features/sales/components/SalesProfitSection'
import { won } from '@/lib/format'

const HOURLY_WAGE = 10320 // 2026 최저시급 — 근무 시간 조정 절감액 추정용 (시연)
const monthEndOf = (date) => {
  const [y, m] = date.split('-').map(Number)
  return new Date(Date.UTC(y, m, 0)).toISOString().slice(0, 10)
}
const pct = (v) => (v === null ? '—' : `${Math.abs(v).toFixed(0)}%`)

const CAUSE_STEPS = (range) => [
  { label: '매출 추이 확인', detail: `${range} · 지난달 같은 기간과 비교` },
  { label: '요일별 매출 비교', detail: '하루 평균 매출이 낮은 요일 찾기' },
  { label: '비용 구조 확인', detail: '임대료 · 인건비 · 재료 원가' },
  { label: '원인 정리', detail: '매출 · 이익에 영향을 준 점 3가지' },
]
const PLAN_STEPS = [
  { label: '원인 다시 확인', detail: '지난달 대비 · 약한 요일 · 비용 비율' },
  { label: '인건비 · 근무 시간 검토', detail: '손님이 적은 시간대 근무' },
  { label: '혜택 · 프로모션 후보 찾기', detail: '한가한 요일 · 시간대' },
  { label: '발주량 조정 검토', detail: '예상 매출에 맞춘 발주 추천' },
]

/**
 * 43 매출 분석 (UF-18) — 위에서부터 ① 예상 매출(예측 그래프 + AI 원인 분석 · 발주 추천으로 이동, 시연)
 *   ② 예상 이익 · 원가율 · 비용 구성(실제 API: /sales/profit · /sales/costs, SalesProfitSection) ③ 확인이 필요한 거래(시연)
 *   AI 원인 분석 → (이어서) 매출에 따른 운영 제안: 팝업에서 4단계 분석을 보여 준 뒤 결과를 띄운다 (AiAnalysis)
 *   예측 · 분석 문장은 시연 자료로 계산한 값이다 (analytics.forecastMonthEnd · salesInsights)
 */
export default function CostsPage() {
  const navigate = useNavigate()
  const { data: costs } = useCosts()
  const { data: costForecast } = useCostForecast()
  const { data: analytics } = useSalesAnalytics()
  // null | 'cause-run' | 'cause' | 'plan-run' | 'plan' — 버튼을 누를 때마다 'AI가 분석하고 있어요'를 먼저 보여 준다
  const [ai, setAi] = useState(null)

  const model = useMemo(() => forecastMonthEnd(analytics.days, monthEndOf(analytics.availableTo)), [analytics])
  const revenue = model.total
  const range = `${formatSalesDate(model.actual[0].date)}–${formatSalesDate(model.actual.at(-1).date)}`
  const insight = useMemo(() => salesInsights({ days: analytics.days, comparisonDays: analytics.comparisonDays, costs, revenue }), [analytics, costs, revenue])
  const saving = HOURLY_WAGE * 4 * 4 // 약한 요일 오후 4시간 × 한 달 4번
  const goOrders = () => navigate('/orders#order-recommendation')

  return (
    <Screen title="매출" back={false} tab wide compact>
      <SalesTabs />
      <div className="flex flex-wrap items-start justify-between gap-2"><div><h2 className="text-h2 font-bold text-ink">매출 분석</h2><p className="mt-1 text-label text-ink-sub">월말까지 매출을 예측하고, 원인과 할 일을 AI와 함께 살펴봐요.</p></div></div>

      {/* ① 예상 매출 */}
      <Card tone="line" gap="gap-4" pad="p-4 sm:p-6">
        <div className="flex flex-wrap items-center justify-between gap-2"><H2>예상 매출</H2><Pill tone="blue">AI 예측 · 시연 모델</Pill></div>
        <div className="flex flex-wrap items-end justify-between gap-3 rounded-input bg-woori-tint p-4">
          <div><p className="text-caption text-ink-sub">{Number(analytics.availableTo.slice(5, 7))}월 예상 매출</p><p className="num mt-1 text-[26px] leading-tight font-bold text-woori-deep lg:text-[30px]">{won(revenue)}<span className="ml-1 text-label">원</span></p></div>
          <p className="text-caption text-ink-sub">실제 {won(model.actualTotal)}원 ({range}) + 예상 {won(model.forecastTotal)}원 ({formatSalesDate(model.forecast[0]?.date ?? model.actual.at(-1).date)}–{formatSalesDate(monthEndOf(analytics.availableTo))})</p>
        </div>
        <SalesForecastChart model={model} />
        <p className="flex items-start gap-2 text-caption text-ink-sub"><Info size={15} className="mt-0.5 shrink-0" aria-hidden="true" />요일별 최근 4주 평균으로 계산한 시연 예측이에요. 범위는 같은 요일 매출의 최저 · 최고예요.</p>
        <div className="grid gap-2 sm:grid-cols-2">
          <Button onClick={() => setAi('cause-run')}><Sparkles size={17} className="mr-1.5" aria-hidden="true" />AI로 원인 분석하기</Button>
          <Button variant="outline" onClick={goOrders}>매출 기반 AI 발주 추천 보기 ›</Button>
        </div>
      </Card>

      {/* ② 예상 이익 · 원가율 · 비용 구성 (실제 API) */}
      <SalesProfitSection />

      {/* ③ 확인이 필요한 거래 — 금융 거래 분류 화면은 아직 시연 자료 */}
      <Card tone="amber" gap="gap-4" pad="p-4 sm:p-5">
        <H2><span className="flex items-center gap-2"><AlertTriangle size={19} className="shrink-0 text-warning" aria-hidden="true" />확인이 필요한 거래 <span className="text-warning">{costForecast.reviews.length}건</span></span></H2>
        <div className="self-start"><Pill tone="gray">시연 데이터</Pill></div>
        <p className="text-caption text-ink-sub">분류와 중복 여부를 확인하면 예상 이익을 더 정확하게 볼 수 있어요.</p>
        {costForecast.reviews.map((review) => (
          <div key={review.id} className="rounded-input bg-white/75 p-3.5">
            <div className="flex flex-wrap items-center justify-between gap-2"><p className="text-label font-bold text-ink">{review.title}</p><p className="num text-body font-bold text-warning">{won(review.amount)}원</p></div>
            <p className="mt-1 text-caption text-ink-sub">{review.source}</p><p className="mt-2 text-caption font-medium text-warning">{review.reason}</p>
          </div>
        ))}
        <Button variant="outline" to="/sales/costs/classify">분류 확인하기</Button>
        <Link to={`/sales/costs/new?category=${encodeURIComponent('포장재')}`} className="inline-flex min-h-11 items-center gap-0.5 self-start rounded-lg px-1 text-label font-bold text-amber-800 hover:underline focus-visible:outline-2 focus-visible:outline-woori-blue">포장재 단가가 빠져 있어요 · 입력하기 <ChevronRight size={14} aria-hidden="true" /></Link>
      </Card>
      <p className="text-caption text-ink-sub">예상 매출 · AI 분석 · 확인이 필요한 거래는 시연 자료예요. 예상 이익 · 비용 분석은 서버 계산값이며 확정 이익이 아니에요.</p>

      <Sheet open={Boolean(ai)} onOpenChange={(open) => { if (!open && !ai?.endsWith('-run')) setAi(null) }} title={ai?.startsWith('plan') ? '매출에 따른 운영 제안' : 'AI 매출 원인 분석'} description="시연 자료로 분석한 결과예요. 실제 변경은 사장님이 정해요.">
        {ai === 'cause-run' && <AiAnalysis title="AI가 매출 원인을 분석하고 있어요" steps={CAUSE_STEPS(range)} onDone={() => setAi('cause')} />}
        {ai === 'cause' && (
          <div className="flex flex-col gap-3 pb-4">
            <Finding icon={insight.change !== null && insight.change < 0 ? TrendingDown : TrendingUp} title={insight.change === null ? '지난달과 비교할 자료가 없어요' : `지난달 같은 기간보다 매출이 ${pct(insight.change)} ${insight.change < 0 ? '줄었어요' : '늘었어요'}`} detail={`${range} 기준`} />
            <Finding icon={CalendarDays} title={`${insight.weakest.label}요일 매출이 가장 낮아요`} detail={`하루 평균 ${won(insight.weakest.average)}원 · 가장 높은 ${insight.strongest.label}요일의 ${Math.round((insight.weakest.average / insight.strongest.average) * 100)}%`} />
            <Finding icon={Users} title={`인건비가 예상 매출의 ${pct(insight.laborRatio)}예요`} detail={`임대료까지 합친 고정비는 ${pct(insight.fixedRatio)} · 매출이 적은 날에도 그대로 나가요`} tone="amber" />
            <Button onClick={() => setAi('plan-run')}>매출에 따른 운영 제안 보기 ›</Button>
          </div>
        )}
        {ai === 'plan-run' && <AiAnalysis title="AI가 운영 제안을 만들고 있어요" state="composing" steps={PLAN_STEPS} onDone={() => setAi('plan')} />}
        {ai === 'plan' && (
          <div className="flex flex-col gap-3 pb-4">
            <Suggestion title={`${insight.weakest.label}요일 오후 근무를 1명 줄여 보세요`} detail={`손님이 가장 적은 ${insight.weakest.label}요일 오후 4시간을 줄이면 한 달 약 ${won(saving)}원을 아낄 수 있어요 (최저시급 기준 추정).`} />
            <Suggestion title={`${insight.weakest.label}요일 한가한 시간에 혜택을 걸어 보세요`} detail="AI가 추천한 프로모션을 확인하고, 기간 · 시간대를 맞춰 보세요." action={{ label: '추천 프로모션 보기', onClick: () => navigate('/promotions') }} />
            <Suggestion title="예상 매출에 맞춰 발주량을 맞춰 두세요" detail="남은 기간 예상 판매로 모자랄 재료를 골라 뒀어요." action={{ label: '발주 추천 보기', onClick: goOrders }} />
            <p className="text-caption text-ink-sub">AI 제안은 참고용이에요. 근무표 · 혜택 · 발주는 사장님이 확인하고 정해요.</p>
          </div>
        )}
      </Sheet>
    </Screen>
  )
}

function Finding({ icon: Icon, title, detail, tone = 'tint' }) {
  return (
    <Card tone={tone} gap="gap-1" pad="p-4">
      <p className="flex items-start gap-2 text-body font-bold text-ink"><Icon size={18} aria-hidden="true" className="mt-0.5 shrink-0 text-woori-deep" />{title}</p>
      <p className="pl-[26px] text-caption text-ink-sub">{detail}</p>
    </Card>
  )
}

function Suggestion({ title, detail, action }) {
  return (
    <Card tone="line" gap="gap-2" pad="p-4">
      <p className="text-body font-bold text-ink">{title}</p>
      <p className="text-caption text-ink-sub">{detail}</p>
      {action && <button type="button" onClick={action.onClick} className="min-h-11 self-start rounded-lg px-1 text-label font-bold text-woori-deep hover:underline focus-visible:outline-2 focus-visible:outline-woori-blue">{action.label} ›</button>}
    </Card>
  )
}
