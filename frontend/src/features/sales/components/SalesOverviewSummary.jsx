import { formatSalesCount, formatSalesWon } from '../salesModel'
import SalesOrderTypes from './SalesOrderTypes'

const METRICS = [
  { label: '총 매출', key: 'salesAmount', format: formatSalesWon, help: '선택한 기간의 할인·취소가 반영된 판매 순매출이에요.' },
  { label: '객단가', key: 'averageOrderValue', format: formatSalesWon, help: '판매 순매출을 구매 건수로 나눈 서버 계산값이에요. 구매가 없으면 확인할 수 없어요.' },
  { label: '구매 건수', key: 'orderCount', format: formatSalesCount, help: '취소 후 남은 상품이 있는 주문 건수예요. 결제 횟수와는 달라요.' },
]

/** 서버 수치와 증감률을 작은 요약 카드로 표시한다. */
export default function SalesOverviewSummary({ data, loading, comparisonCaption = '비교 기간' }) {
  return <section aria-label="매출 요약" aria-busy={loading} className="grid min-w-0 grid-cols-2 gap-3 md:grid-cols-3">
    {METRICS.map((item) => {
      const totals = data?.totals
      const comparison = data?.comparison
      const change = comparison?.[item.key]
      const rate = change?.rate == null ? null : Number(change.rate)
      const direction = change?.amount == null ? 0 : Math.sign(Number(change.amount))
      return <section key={item.label} aria-label={item.label} aria-description={`${item.help} ${comparisonCaption} 대비 증감률.`} className="flex min-h-[88px] min-w-0 flex-col gap-1.5 rounded-card bg-surface-muted p-3">
        <h3 className="text-[12px] text-ink-sub sm:text-caption">{item.label}</h3>
        <div className="flex flex-wrap items-baseline gap-x-2 gap-y-1">
          <p className="num break-words text-[clamp(17px,4.4vw,22px)] font-bold leading-tight text-ink lg:text-[26px]">{loading ? '…' : item.format(totals?.[item.key])}</p>
          {!loading && <span className={`num whitespace-nowrap text-[11px] font-semibold sm:text-caption ${direction > 0 ? 'text-danger' : direction < 0 ? 'text-woori-blue' : 'text-ink-sub'}`}>{rate != null && Number.isFinite(rate) ? `${direction > 0 ? '▲ ' : direction < 0 ? '▼ ' : ''}${Math.abs(rate).toFixed(1)}%` : '비교 불가'}</span>}
        </div>
      </section>
    })}
    <section aria-label="판매 유형 요약" className="min-h-[88px] min-w-0 rounded-card bg-surface-muted p-3"><SalesOrderTypes data={data} loading={loading} compact /></section>
  </section>
}
