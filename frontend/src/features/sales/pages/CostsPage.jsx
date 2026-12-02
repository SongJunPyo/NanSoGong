import { useMemo, useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { CalendarDays, Sparkles, TrendingDown, TrendingUp, Users } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Button, Card, H2 } from '@/components/common/ui'
import { Sheet } from '@/components/ui/sheet'
import AiAnalysis from '@/components/common/AiAnalysis'
import { useCosts, useSalesAnalytics } from '@/features/sales/queries'
import { formatSalesDate, salesInsights } from '@/features/sales/analytics'
import SalesForecastSection from '@/features/sales/components/SalesForecastSection'
import SalesTabs from '@/features/sales/components/SalesTabs'
import SalesProfitSection from '@/features/sales/components/SalesProfitSection'
import ExpenseReviewSummary from '@/features/sales/components/ExpenseReviewSummary'
import { won } from '@/lib/format'

const HOURLY_WAGE = 10320 // 2026 최저시급 — 근무 시간 조정 절감액 추정용 (시연)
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
 * 43 매출 분석 (UF-18) — 위에서부터 ① 예상 매출(저장된 수요예측의 현재 판매가 환산)
 *   ② 예상 이익 · 원가율 · 비용 구성(실제 API: /sales/profit · /sales/costs, SalesProfitSection) ③ 거래 분류 · 중복 확인(실제 API)
 *   AI 원인 분석 → (이어서) 매출에 따른 운영 제안: 팝업에서 4단계 분석을 보여 준 뒤 결과를 띄운다 (AiAnalysis)
 *   AI 분석만 별도 시연 자료로 계산한다 (salesInsights). 실제 예상 판매액과 섞지 않는다
 */
export default function CostsPage() {
  const navigate = useNavigate()
  const { data: costs } = useCosts()
  const { data: analytics } = useSalesAnalytics()
  // null | 'cause-run' | 'cause' | 'plan-run' | 'plan' — 버튼을 누를 때마다 'AI가 분석하고 있어요'를 먼저 보여 준다
  const [ai, setAi] = useState(null)

  const range = `${formatSalesDate(analytics.availableFrom)}–${formatSalesDate(analytics.availableTo)}`
  // AI 시연 팝업의 입력이다. 실제 예상 판매액 API나 그래프와 섞지 않는다.
  const insight = useMemo(() => salesInsights({ days: analytics.days, comparisonDays: analytics.comparisonDays, costs,
    revenue: analytics.days.reduce((sum, day) => sum + day.amount, 0) }), [analytics, costs])
  const saving = HOURLY_WAGE * 4 * 4 // 약한 요일 오후 4시간 × 한 달 4번
  const goOrders = () => navigate('/orders#order-recommendation')

  return (
    <Screen title="매출" back={false} tab wide compact>
      <SalesTabs />
      <div className="flex flex-wrap items-start justify-between gap-2"><div><h2 className="text-h2 font-bold text-ink">매출 분석</h2><p className="mt-1 text-label text-ink-sub">확보된 예측의 판매액과 현재 비용·예상 이익을 확인해요.</p></div></div>

      <SalesForecastSection />
      <Card tone="line" gap="gap-3" pad="p-4 sm:p-6">
        <H2>AI 원인 분석 · 운영 제안 (시연)</H2>
        <p className="text-caption text-ink-sub">아래 AI 분석은 별도 시연 자료예요. 위 예상 판매액을 분석한 결과가 아니에요.</p>
        <div className="grid gap-2 sm:grid-cols-2">
          <Button onClick={() => setAi('cause-run')}><Sparkles size={17} className="mr-1.5" aria-hidden="true" />AI로 시연 원인 분석하기</Button>
          <Button variant="outline" onClick={goOrders}>매출 기반 AI 발주 추천 보기 ›</Button>
        </div>
      </Card>

      {/* ② 예상 이익 · 원가율 · 비용 구성 (실제 API) */}
      <SalesProfitSection />

      {/* ③ 실제 금융 거래 분류 · 중복 확인 */}
      <ExpenseReviewSummary />
      <p className="text-caption text-ink-sub">예상 판매액 · 예상 이익 · 비용 분석은 서버 계산값이에요. AI 원인 분석 · 운영 제안은 별도 시연 자료이며 확정 이익이 아니에요.</p>

      <Sheet open={Boolean(ai)} onOpenChange={(open) => { if (!open && !ai?.endsWith('-run')) setAi(null) }} title={ai?.startsWith('plan') ? '매출에 따른 운영 제안' : 'AI 매출 원인 분석'} description="시연 자료로 분석한 결과예요. 실제 변경은 사장님이 정해요.">
        {ai === 'cause-run' && <AiAnalysis title="AI가 매출 원인을 분석하고 있어요" steps={CAUSE_STEPS(range)} onDone={() => setAi('cause')} />}
        {ai === 'cause' && (
          <div className="flex flex-col gap-3 pb-4">
            <Finding icon={insight.change !== null && insight.change < 0 ? TrendingDown : TrendingUp} title={insight.change === null ? '지난달과 비교할 자료가 없어요' : `지난달 같은 기간보다 매출이 ${pct(insight.change)} ${insight.change < 0 ? '줄었어요' : '늘었어요'}`} detail={`${range} 기준`} />
            <Finding icon={CalendarDays} title={`${insight.weakest.label}요일 매출이 가장 낮아요`} detail={`하루 평균 ${won(insight.weakest.average)}원 · 가장 높은 ${insight.strongest.label}요일의 ${Math.round((insight.weakest.average / insight.strongest.average) * 100)}%`} />
            <Finding icon={Users} title={`인건비가 시연 기간 매출의 ${pct(insight.laborRatio)}예요`} detail={`임대료까지 합친 고정비는 시연 기간 매출의 ${pct(insight.fixedRatio)} · 매출이 적은 날에도 그대로 나가요`} tone="amber" />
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
