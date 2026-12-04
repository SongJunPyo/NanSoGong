import { useState } from 'react'
import { Link } from 'react-router-dom'
import { AlertTriangle, Plus } from 'lucide-react'
import { Button, Card, H2, P, Pill } from '@/components/common/ui'
import { Spinner } from '@/components/ui/loading'
import { InlineError } from '@/components/ui/inline-error'
import SalesDateRange from '@/features/sales/components/SalesDateRange'
import { useSalesProfit } from '@/features/sales/queries'
import { formatSalesDate } from '@/features/sales/analytics'
import {
  PROFIT_MISSING, PROFIT_STATUS, categoryRoundingDiffers, costCompositionRows, costMissingItems, expenseCategoryLabel, expenseLineSub,
  formatProfitPercent, formatProfitWon, profitRateNote, unconfirmedByMonth,
} from '@/features/sales/profitModel'
import { cashflowDefaultRange } from '@/utils/cashflow'
import { formatCashflowSyncedAt } from '@/utils/format'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'

/**
 * 예상 이익(UF-18 4 · 5단계, 구현-5-5) · 원가율 · 비용 구성(UF-18 3단계, 구현-5-4) — 서버 계산값을 그대로 보여 준다.
 * 확인 불가(null)는 0원 · 0% 로 바꾸지 않고, 반영 · 누락 항목과 추정 가정을 함께 보여 준다 (domain.md 예상 이익).
 * 예상 이익 · 원가율 · 비용 구성은 /sales/profit 응답 하나로 보여 준다. 두 API 를 따로 부르면 다른 시점 값이 섞일 수 있다 (PR #190 리뷰).
 */
export default function SalesProfitSection() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  if (!memberId) return <Card><P>로그인 후 예상 이익을 조회할 수 있어요.</P><Link to="/login" className="font-bold text-woori-deep">로그인하기</Link></Card>
  if (!storeId) return <Card><P>예상 이익을 조회할 매장을 먼저 선택해 주세요.</P><Link to="/" className="font-bold text-woori-deep">홈에서 매장 선택</Link></Card>
  // 회원 · 세션 · 매장이 바뀌면 기간 · 화면 상태를 처음부터 다시 시작한다
  return <ProfitContent key={`${memberId}:${epoch}:${storeId}`} />
}

function ProfitContent() {
  const [range, setRange] = useState(cashflowDefaultRange)
  const profitQuery = useSalesProfit(range)
  const profit = profitQuery.data
  const label = `${formatSalesDate(range.from, true)} – ${formatSalesDate(range.to, true)}`

  return (
    <section aria-labelledby="expected-profit" className="flex flex-col gap-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <h3 id="expected-profit" className="text-h2 font-bold text-ink">예상 이익 · 비용 분석</h3>
        <SalesDateRange range={range} onChange={setRange} />
      </div>
      <div className="flex flex-wrap gap-2"><Button variant="outline" to="/sales/costs/new"><Plus size={17} className="mr-1" aria-hidden="true" />비용 추가</Button><Button variant="outline" to="/sales/costs/manage">비용 관리 · 월별 확인</Button></div>
      {profitQuery.isLoading ? <Card><Spinner showLabel label="예상 이익을 계산하고 있어요" /></Card>
        : profitQuery.isError ? <Card tone="warn">
          <InlineError>{profitQuery.error.message}</InlineError>
          <button type="button" onClick={() => profitQuery.refetch()} className="min-h-11 rounded-input border border-line bg-white px-3 font-bold text-woori-deep">다시 조회</button>
        </Card>
          : profit && <>
            <ProfitHero profit={profit} label={label} />
            <MissingNotice profit={profit} range={range} />
            <div className="grid items-start gap-4 xl:grid-cols-[1.4fr_1fr] lg:gap-6">
              <ProfitBreakdown profit={profit} />
              <CostComposition profit={profit} />
            </div>
            <AppliedExpenses expenses={profit.expenses} range={range} />
            <Card tone="line" gap="gap-2" pad="p-4 sm:p-5">
              <details>
                <summary className="min-h-11 cursor-pointer content-center text-label font-bold text-ink">적용 기준 · 추정 가정</summary>
                <ul className="mt-2 flex list-disc flex-col gap-1.5 pl-5 text-caption text-ink-sub">
                  {[...profit.basis, ...profit.assumptions].map((line) => <li key={line}>{line}</li>)}
                </ul>
                <p className="mt-2 text-caption text-ink-sub">{formatCashflowSyncedAt(profit.asOf)}으로 계산했어요 · 나중에 들어온 취소나 비용 수정으로 지난 기간 값이 바뀔 수 있어요.</p>
              </details>
            </Card>
          </>}
    </section>
  )
}

function ProfitHero({ profit, label }) {
  const status = PROFIT_STATUS[profit.status] ?? { label: profit.status, tone: 'deep' }
  const note = profitRateNote(profit)
  return (
    <div className="bg-hero flex flex-wrap items-center justify-between gap-4 rounded-hero px-5 py-5 text-white lg:px-6">
      <div className="min-w-0">
        <p className="text-caption text-[#d9ebfa]">{label} 예상 이익</p>
        <p className="num mt-1 break-all text-[28px] leading-tight font-bold lg:text-[32px]">{formatProfitWon(profit.expectedProfit)}</p>
        <div className="mt-2"><Pill tone={status.tone}>{status.label}</Pill></div>
      </div>
      <div className="max-w-[220px] rounded-input bg-white/15 px-4 py-3">
        <p className="text-caption text-white/80">이익률</p>
        <p className="num mt-1 text-xl font-bold">{formatProfitPercent(profit.profitRate)}</p>
        {note && <p className="mt-1 text-caption text-white/80">{note}</p>}
      </div>
    </div>
  )
}
function MissingNotice({ profit, range }) {
  const reasons = costMissingItems(profit.material.missingItems)
  const months = unconfirmedByMonth(profit.unconfirmed, range)
  if (!profit.missing.length) return null
  return (
    <Card tone="amber" gap="gap-2" pad="p-4 sm:p-5">
      <H2><span className="flex items-center gap-2"><AlertTriangle size={19} className="shrink-0 text-warning" aria-hidden="true" />반영되지 않은 항목</span></H2>
      <ul className="flex flex-col gap-1.5 text-label text-ink">
        {profit.missing.map((code) => <li key={code}>· {PROFIT_MISSING[code] ?? code}</li>)}
      </ul>
      {reasons.length > 0 && <p className="text-caption text-ink-sub">원가 미확인 판매: {reasons.map((r) => `${r.label} ${r.count}건`).join(' · ')}</p>}
      {months.length > 0 && <p className="text-caption text-ink-sub">비용 입력 미확인: {months.map((m) => `${m.label} ${m.categories}`).join(' / ')}</p>}
      <P tone="mute" small>판매 자료나 원가가 빠지면 예상 이익은 확인 불가로 보여 줘요. 비용 입력만 미확인이면 입력된 비용 기준으로 계산해요.</P>
    </Card>
  )
}

function ProfitBreakdown({ profit }) {
  const m = profit.material
  const materialSub = m.amount === null
    ? `확인된 판매만 ${formatProfitWon(m.confirmedAmount)} · 원가 반영률 ${formatProfitPercent(m.coverageRate)}`
    : `판매 기준 추정 · 원가 반영률 ${formatProfitPercent(m.coverageRate)}`
  return (
    <Card tone="line" gap="gap-3" pad="p-4 sm:p-6">
      <H2>예상 이익 계산</H2>
      <dl className="divide-y divide-line">
        <Row title="매출" sub={profit.salesFullyReceived ? 'POS 판매일 기준' : '받지 못한 날이 있어요'} value={formatProfitWon(profit.salesAmount)} strong />
        <Row title="− 재료 · 포장재 원가" sub={materialSub} value={formatProfitWon(m.amount)} />
        <Row title="− 운영 비용" sub="아래 분류의 합계 · 기간 배분 후" value={formatProfitWon(profit.operatingCost)} />
        {profit.categories.map((c) => (
          <Row key={c.category} title={expenseCategoryLabel(c.category)} sub={c.confirmed ? '입력 확인' : '입력 미확인'} value={formatProfitWon(c.amount)} warn={!c.confirmed} detail />
        ))}
      </dl>
      {categoryRoundingDiffers(profit) && <p className="text-caption text-ink-sub">분류별 금액은 각각 반올림해서, 더하면 운영 비용 합계와 1원쯤 다를 수 있어요. 예상 이익은 운영 비용 합계로 계산해요.</p>}
      <div className="flex items-center justify-between gap-3 rounded-input bg-woori-tint p-4">
        <span className="text-label font-bold text-ink">= 예상 이익</span>
        <span className="num text-lg font-bold text-woori-deep">{formatProfitWon(profit.expectedProfit)}</span>
      </div>
    </Card>
  )
}

function CostComposition({ profit }) {
  const rows = costCompositionRows(profit)
  return (
    <Card tone="line" gap="gap-3" pad="p-4 sm:p-6">
      <H2>원가율 · 비용 구성</H2>
      <div className="grid grid-cols-2 gap-2">
        <div className="rounded-input bg-woori-tint p-3"><p className="text-caption text-ink-sub">원가율</p><p className="num mt-1 text-lg font-bold text-woori-deep">{formatProfitPercent(profit.costRate)}</p></div>
        <div className="rounded-input bg-woori-tint p-3"><p className="text-caption text-ink-sub">총비용</p><p className="num mt-1 break-all text-lg font-bold text-woori-deep">{formatProfitWon(profit.totalCost)}</p></div>
      </div>
      <p className="text-caption text-ink-sub">원가율 = 재료 · 포장재 원가 ÷ 매출. 운영 비용은 넣지 않아요.</p>
      <ul className="flex flex-col gap-2.5">
        {rows.map((row) => (
          <li key={row.key} className="flex flex-col gap-1">
            <div className="flex items-center justify-between gap-2 text-label">
              <span className="text-ink">{row.label} <span className="text-caption text-ink-sub">{row.sub}</span></span>
              <span className="num font-bold text-ink">{formatProfitWon(row.amount)} <span className="text-caption font-medium text-ink-sub">{formatProfitPercent(row.share)}</span></span>
            </div>
            <div className="h-1.5 overflow-hidden rounded-full bg-surface-muted" aria-hidden="true">
              <div className="h-full rounded-full bg-woori-blue" style={{ width: `${Math.max(0, Math.min(100, Number(row.share ?? 0)))}%` }} />
            </div>
          </li>
        ))}
      </ul>
      {profit.totalCost === null && <p className="text-caption text-ink-sub">재료 · 포장재 원가를 확인할 수 없어 총비용 · 비중은 계산하지 않았어요.</p>}
    </Card>
  )
}

function AppliedExpenses({ expenses, range }) {
  return (
    <Card tone="line" gap="gap-3" pad="p-4 sm:p-6">
      <H2>계산에 반영된 비용 내역 <span className="text-label font-medium text-ink-sub">{expenses.length}건</span></H2>
      {expenses.length === 0 ? <P>이 기간에 반영된 비용이 없어요. 비용 입력을 확인해 주세요.</P> : (
        <ul className="divide-y divide-line">
          {expenses.map((e) => (
            <li key={e.expenseId} className="flex flex-wrap items-start justify-between gap-2 py-3 first:pt-0">
              <div className="min-w-0">
                <p className="text-body font-bold text-ink">{expenseCategoryLabel(e.category)}{e.memo ? <span className="ml-1.5 text-label font-medium text-ink-sub">{e.memo}</span> : null}</p>
                <p className="text-caption text-ink-sub">{expenseLineSub(e, formatSalesDate, range)}</p>
              </div>
              <div className="ml-auto text-right">
                <p className="num text-body font-bold text-ink">{formatProfitWon(e.appliedAmount)}</p>
                {Number(e.amount) !== Number(e.appliedAmount) && <p className="text-caption text-ink-sub">원래 {formatProfitWon(e.amount)}</p>}
              </div>
            </li>
          ))}
        </ul>
      )}
      <P tone="mute" small>건별 반영액은 건마다 원 단위로 반올림해서, 더하면 분류 합계와 1원쯤 다를 수 있어요.</P>
    </Card>
  )
}

/** detail: 운영 비용 아래 분류별 세부 줄 (들여쓰고 작게, 합계에 다시 빼지 않는다) */
function Row({ title, sub, value, strong = false, warn = false, detail = false }) {
  const titleClass = strong ? 'text-body font-bold text-ink' : detail ? 'text-label text-ink-sub' : 'text-body text-ink'
  const valueClass = strong ? 'num text-body font-bold text-woori-deep' : detail ? 'num text-label text-ink-sub' : 'num text-body font-bold text-ink'
  return (
    <div className={detail ? 'flex items-center justify-between gap-3 py-2 pl-4' : 'flex items-center justify-between gap-3 py-3 first:pt-0'}>
      <dt><span className={titleClass}>{title}</span><span className={warn ? 'block text-caption text-warning' : 'block text-caption text-ink-sub'}>{sub}</span></dt>
      <dd className={valueClass}>{value}</dd>
    </div>
  )
}
