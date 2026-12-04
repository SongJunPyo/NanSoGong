import { useSalesProfit } from '../queries'
import { PROFIT_MISSING, profitSummaryText, unconfirmedByMonth } from '../profitModel'
import { salesReceivedLabel } from '../salesModel'
import { formatCashflowSyncedAt } from '@/utils/format'

/** 총매출과 같은 기간의 서버 계산값. 수신 범위·누락 사유는 접힌 설명에 보존한다. */
export default function SalesProfitSummary({ range, sales, neutral = false }) {
  const query = useSalesProfit(range)
  const profit = query.data
  const unconfirmed = unconfirmedByMonth(profit?.unconfirmed, range)
  return <div className={`mt-2 text-caption ${neutral ? 'text-ink-sub' : 'text-[#d9ebfa]'}`}>
    <p aria-live="polite">{profitSummaryText(query)}</p>
    {query.isError && <button type="button" disabled={query.isFetching} onClick={() => query.refetch()} className="min-h-11 rounded px-1 text-left font-bold underline underline-offset-2 focus-visible:outline-2 focus-visible:outline-current disabled:opacity-50">{query.isFetching ? '조회 중…' : '예상 이익 다시 조회'}</button>}
    <details className="mt-1">
      <summary className="min-h-11 w-fit cursor-pointer content-center rounded focus-visible:outline-2 focus-visible:outline-current">계산·자료 기준</summary>
      <div className="flex flex-col gap-1 rounded-lg bg-black/10 p-3 leading-relaxed">
        <p>예상 이익 = 매출 − 재료 · 포장재 원가 − 운영 비용. 확정 이익이 아닌 추정값이에요.</p>
        {sales && <p>{salesReceivedLabel(sales)}</p>}
        {query.isError ? <p role="alert">{query.error.message}</p> : <>
          {profit?.missing?.length > 0 && <ul>{profit.missing.map((code) => <li key={code}>· {PROFIT_MISSING[code] ?? code}</li>)}</ul>}
          {unconfirmed.length > 0 && <p>비용 입력 미확인: {unconfirmed.map((month) => `${month.label} ${month.categories}`).join(' / ')}</p>}
          {profit?.asOf && <p>예상 이익 조회 · {formatCashflowSyncedAt(profit.asOf)}</p>}
        </>}
      </div>
    </details>
  </div>
}
