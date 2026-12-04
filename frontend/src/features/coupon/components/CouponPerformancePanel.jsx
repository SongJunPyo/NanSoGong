import { useState } from 'react'
import { usePromotionPerformance, usePromotionRedemptions } from '../queries'
import { couponComparisonMetrics, couponUsageMetrics, couponReasonMessages, COUPON_EVENT_TYPES } from '../couponReadModel'
import { formatCashflowAmount, formatCashflowSyncedAt } from '@/utils/format'
import CouponCollectionNotice from './CouponCollectionNotice'

export function CouponQueryError({ query, label }) {
  return query.isError && <div role="alert" className="rounded-input bg-warning-bg p-3 text-caption text-ink-sub">{query.error.message}{query.data && ' · 이전 조회 결과를 표시하고 있어요.'}<button type="button" disabled={query.isFetching} onClick={() => query.refetch()} className="ml-2 min-h-11 cursor-pointer rounded-lg px-2 font-bold text-woori-deep">{label} 다시 조회</button></div>
}

export function CouponComparisonChart({ comparison }) {
  if (!comparison?.comparable) return <div className="rounded-input bg-surface-muted p-5 text-caption text-ink-sub"><p className="font-bold text-ink">전후 비교할 자료가 아직 부족해요.</p><ul className="mt-2 list-disc pl-4">{couponReasonMessages(comparison?.limitations).map((line) => <li key={line}>{line}</li>)}</ul></div>
  const metrics = couponComparisonMetrics(comparison)
  return <div className="grid min-w-0 gap-4 sm:grid-cols-2">
    {metrics.map((metric, i) => {
      const before = comparison.before?.[i ? 'orderCount' : 'salesAmount']
      const during = comparison.during?.[i ? 'orderCount' : 'salesAmount']
      const maximum = Math.max(1, Number(before) || 0, Number(during) || 0)
      return <figure key={metric.label} className="min-w-0 rounded-card border border-line p-4 sm:p-5">
        <figcaption className="flex flex-wrap items-baseline justify-between gap-2"><span className="font-bold text-ink">{metric.label} 변화</span><span className="text-caption font-bold text-woori-deep">{metric.change} ({metric.rate})</span></figcaption>
        <div className="mt-5 space-y-4">{[['운영 전', before, metric.before, 'bg-ink-mute/50'], ['운영 중', during, metric.during, 'bg-woori-blue']].map(([label, raw, value, color]) => <div key={label}><div className="mb-1 flex justify-between gap-2 text-caption"><span className="text-ink-sub">{label}</span><strong className="text-ink">{value}</strong></div><div aria-hidden="true" className="h-5 overflow-hidden rounded-md bg-surface-muted"><div className={`h-full rounded-md ${color}`} style={{ width: `${raw == null ? 0 : Math.max(0, Number(raw)) / maximum * 100}%` }} /></div></div>)}</div>
        <p className="mt-4 text-[11px] text-ink-sub">운영 전 {comparison.before.from}~{comparison.before.to}<br />운영 중 {comparison.during.from}~{comparison.during.to}</p>
      </figure>
    })}
  </div>
}

export default function CouponPerformancePanel({ couponId, range }) {
  const query = usePromotionPerformance(couponId, range)
  const data = query.data
  return <div className="space-y-4" aria-busy={query.isFetching}>
    <CouponQueryError query={query} label="쿠폰 성과" />
    {!data && !query.isError && <p role="status" className="rounded-card bg-woori-tint p-6 text-center text-caption text-ink-sub">쿠폰 성과를 불러오고 있어요.</p>}
    {data && <>
      <div className="grid min-w-0 gap-3 sm:grid-cols-3">{couponUsageMetrics(data.item.usage).slice(0, 3).map(([label, value]) => <div key={label} className="min-w-0 rounded-card bg-surface-muted p-5"><p className="text-caption text-ink-sub">{label}</p><p className="mt-3 break-words text-[28px] leading-tight font-bold tracking-tight text-ink">{value}</p><p className="mt-3 text-[11px] text-ink-sub">선택 기간의 수신 기록 기준</p></div>)}</div>
      <CouponComparisonChart comparison={data.comparison} />
      <p className="text-caption leading-relaxed text-ink-sub">매장 전체 매출과 주문 수를 비교한 결과예요. 쿠폰만으로 생긴 효과로 단정할 수 없어요.</p>
      <CouponCollectionNotice collection={data.collection} />
      <details className="rounded-input border border-line p-4 text-caption text-ink-sub"><summary className="cursor-pointer font-bold text-ink">자료 기준·추가 지표</summary><dl className="mt-3 grid grid-cols-2 gap-3">{couponUsageMetrics(data.item.usage).slice(3).map(([label, value]) => <div key={label}><dt>{label}</dt><dd className="font-bold text-ink">{value}</dd></div>)}</dl><ul className="mt-3 list-disc pl-4">{couponReasonMessages(data.item.usage.missingReasons).map((line) => <li key={line}>{line}</li>)}</ul><p className="mt-3">조회 시각 · {formatCashflowSyncedAt(data.asOf)}</p></details>
    </>}
  </div>
}

export function CouponRedemptionList({ couponId, range }) {
  const [page, setPage] = useState(0)
  const query = usePromotionRedemptions(couponId, range, page)
  const events = query.data?.events
  if (events && !query.isFetching && page > Math.max(0, events.totalPages - 1)) setPage(Math.max(0, events.totalPages - 1))
  return <section className="space-y-3 border-t border-line pt-4">
    <h3 className="text-label font-bold text-ink">사용·취소·환불 내역</h3><CouponQueryError query={query} label="사용 내역" />
    {!events && !query.isError && <p role="status" className="text-caption text-ink-sub">사용 내역을 불러오고 있어요.</p>}
    {events && <><p className="text-caption text-ink-sub">받은 기록 {events.totalElements}건 · 이벤트 발생일 기준이며 사용일 기준 성과와 건수가 다를 수 있어요.</p>{events.content.length ? <ul className="space-y-2">{events.content.map((event) => <li key={event.redemptionId} className="space-y-1 rounded-input bg-surface-muted p-3 text-caption"><div className="flex justify-between gap-2"><strong>{COUPON_EVENT_TYPES[event.eventType] ?? '유형 확인 필요'}</strong><span className="text-ink-sub">{formatCashflowSyncedAt(event.occurredAt)}</span></div><p>할인 {formatCashflowAmount(event.discountAmount, true)} · 주문 {formatCashflowAmount(event.orderAmount)}</p></li>)}</ul> : <p className="text-caption text-ink-sub">받은 기록이 없어요. 실제 사용이 0건이라는 뜻은 아니에요.</p>}<div className="flex items-center justify-between gap-3 text-caption"><button type="button" disabled={page === 0 || query.isFetching} onClick={() => setPage(page - 1)} className="min-h-11 px-3 font-bold text-woori-deep disabled:opacity-40">이전</button><span>{events.totalPages ? `${page + 1} / ${events.totalPages}` : '0 / 0'}</span><button type="button" disabled={events.last || query.isFetching} onClick={() => setPage(page + 1)} className="min-h-11 px-3 font-bold text-woori-deep disabled:opacity-40">다음</button></div></>}
  </section>
}
