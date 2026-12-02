import { Screen } from '@/components/common/layout'
import SalesForecastSection from '@/features/sales/components/SalesForecastSection'
import SalesTabs from '@/features/sales/components/SalesTabs'
import SalesAiAnalysisSection from '@/features/sales/components/SalesAiAnalysisSection'
import SalesProfitSection from '@/features/sales/components/SalesProfitSection'
import ExpenseReviewSummary from '@/features/sales/components/ExpenseReviewSummary'

/**
 * 43 매출 분석 (UF-18) — 위에서부터 ① 예상 매출(저장된 수요예측의 현재 판매가 환산)
 *   ② AI 원인 분석 · 운영 제안(실제 API: …/agent/sales-analysis, SalesAiAnalysisSection)
 *   ③ 예상 이익 · 원가율 · 비용 구성(실제 API: /sales/profit, SalesProfitSection) ④ 거래 분류 · 중복 확인(실제 API)
 */
export default function CostsPage() {
  return (
    <Screen title="매출" back={false} tab wide compact>
      <SalesTabs />
      <div className="flex flex-wrap items-start justify-between gap-2"><div><h2 className="text-h2 font-bold text-ink">매출 분석</h2><p className="mt-1 text-label text-ink-sub">확보된 예측의 판매액과 현재 비용·예상 이익을 확인해요.</p></div></div>

      <SalesForecastSection />

      {/* ② AI 원인 분석 · 운영 제안 (서버에 저장된 결과) */}
      <SalesAiAnalysisSection />

      {/* ③ 예상 이익 · 원가율 · 비용 구성 (실제 API) */}
      <SalesProfitSection />

      {/* ④ 실제 금융 거래 분류 · 중복 확인 */}
      <ExpenseReviewSummary />
      <p className="text-caption text-ink-sub">예상 판매액 · 예상 이익 · 비용 분석은 서버 계산값이에요. AI 원인 분석은 서버 자료로 관측된 변화를 정리한 것이며 확정 이익이나 확정 원인이 아니에요.</p>
    </Screen>
  )
}
