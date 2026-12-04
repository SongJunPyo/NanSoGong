import { CircleHelp } from 'lucide-react'
import { formatSalesCount, formatSalesWon } from '../salesModel'
import SalesOrderTypes from './SalesOrderTypes'

const METRICS = [
  { label: '총 매출', key: 'salesAmount', format: formatSalesWon, help: '선택한 기간의 할인·취소가 반영된 판매 순매출이에요.' },
  { label: '총 결제금액', key: 'paymentAmount', payment: true, format: formatSalesWon, help: '선택한 주문 영업일의 결제 내역 중 취소되지 않고 승인 상태로 남은 금액이에요. 판매 순매출과 다를 수 있어요.' },
  { label: '객단가', key: 'averageOrderValue', format: formatSalesWon, help: '판매 순매출을 구매 건수로 나눈 서버 계산값이에요. 구매가 없으면 확인할 수 없어요.' },
  { label: '구매 건수', key: 'orderCount', format: formatSalesCount, help: '취소 후 남은 상품이 있는 주문 건수예요. 결제 횟수와는 달라요.' },
  { label: '환불금액', key: 'refundAmount', payment: true, format: formatSalesWon, help: '선택한 주문 영업일의 결제 내역에서 취소가 확인된 금액이에요. 판매 취소액으로 추정하지 않으며 은행 환급 입금액과는 달라요.' },
]

function paymentNotice(status) {
  if (status === 'PARTIAL') return '아직 받지 못한 결제 내역이 있어요'
  if (status === 'UNVERIFIED') return '결제·환불 내역 확인이 필요해요'
  return '결제 내역을 아직 받지 못했어요'
}

function comparisonLabel(item, data, loading) {
  if (loading) return '비교 기간 조회 중…'
  const totals = item.payment ? data?.payments?.totals : data?.totals
  const comparison = item.payment ? data?.payments?.comparison : data?.comparison
  if (item.payment && totals?.status !== 'RECEIVED') return paymentNotice(totals?.status)
  if (item.payment && comparison?.totals?.status !== 'RECEIVED') return `비교 기간 · ${paymentNotice(comparison?.totals?.status)}`
  return `비교 기간 ${item.format(comparison?.totals?.[item.key])}`
}

/** 결제·환불은 별도 서버 집계를 사용한다. 미수신·일부 수신을 판매 금액이나 0원으로 채우지 않는다. */
export default function SalesOverviewSummary({ data, loading }) {
  return <section aria-label="매출 요약" aria-busy={loading} className="grid min-w-0 grid-cols-2 gap-3 md:grid-cols-3">
    {METRICS.map((item) => {
      const totals = item.payment ? data?.payments?.totals : data?.totals
      const comparison = item.payment ? data?.payments?.comparison : data?.comparison
      const change = comparison?.[item.key]
      const rate = change?.rate == null ? null : Number(change.rate)
      const direction = change?.amount == null ? 0 : Math.sign(Number(change.amount))
      return <section key={item.label} aria-label={item.label} className="flex min-h-[104px] min-w-0 flex-col gap-2 rounded-xl bg-surface-muted p-3 sm:p-4">
        <div className="flex items-center justify-between gap-2"><h3 className="text-[12px] text-ink-sub sm:text-caption">{item.label}</h3><span role="img" aria-label={item.help} title={item.help} className="shrink-0 text-ink-mute"><CircleHelp size={13} aria-hidden="true" /></span></div>
        <div className="flex flex-wrap items-baseline gap-x-2 gap-y-1">
          <p className="num break-words text-[clamp(17px,4.5vw,24px)] font-bold leading-tight text-ink lg:text-[26px]">{loading ? '…' : item.payment && totals?.[item.key] == null ? '확인 불가' : item.format(totals?.[item.key])}</p>
          {!loading && <span className={`num whitespace-nowrap text-[11px] font-semibold sm:text-caption ${direction > 0 ? 'text-danger' : direction < 0 ? 'text-woori-blue' : 'text-ink-sub'}`}>{rate != null && Number.isFinite(rate) ? `${direction > 0 ? '▲ ' : direction < 0 ? '▼ ' : ''}${Math.abs(rate).toFixed(1)}%` : '비교 불가'}</span>}
        </div>
        <p className="num text-[11px] leading-relaxed text-ink-sub sm:text-caption">{comparisonLabel(item, data, loading)}</p>
      </section>
    })}
    <section aria-label="판매 유형 요약" className="min-w-0 rounded-xl bg-surface-muted p-3 sm:p-4"><SalesOrderTypes data={data} loading={loading} compact /></section>
  </section>
}
