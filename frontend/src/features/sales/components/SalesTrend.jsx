import { useId, useState } from 'react'
import { CalendarDays, Clock3, TrendingUp } from 'lucide-react'
import { Card, H2 } from '@/components/common/ui'
import { won } from '@/lib/format'
import { SALES_GROUP_BY_ITEMS, formatSalesCount, formatSalesWon, salesBucketLabel, salesGapPath, trimSalesHours } from '@/features/sales/salesModel'
import SalesViewControl from '@/features/sales/components/SalesViewControl'
import SalesLoading from '@/features/sales/components/SalesLoading'

const METRICS = [{ value: 'salesAmount', label: '금액' }, { value: 'orderCount', label: '건수' }]
const formatMetric = (value, metric) => (metric === 'salesAmount' ? formatSalesWon(value) : formatSalesCount(value))
const known = (value) => value != null

/** 위 눈금: 가장 큰 값보다 큰 1 · 2 · 5 × 10ⁿ */
function niceCeiling(max) {
  if (max <= 0) return 1
  const power = 10 ** Math.floor(Math.log10(max))
  return [1, 2, 5, 10].map((step) => step * power).find((value) => value >= max)
}

const axisLabel = (value, metric) => (metric === 'salesAmount' ? `${won(Math.round(value / 1000) / 10)}만` : won(Math.round(value)))

function HourlySales({ buckets, metric }) {
  const hours = trimSalesHours(buckets)
  if (!hours.length) return <p role="status" className="py-12 text-center text-label text-ink-sub">이 기간에 시간대별 판매가 없어요.</p>
  const value = (hour) => Number(hour[metric] ?? 0)
  const peak = hours.reduce((best, hour) => (value(hour) > value(best) ? hour : best), hours[0])
  const maximum = Math.max(...hours.map(value), 1)
  return (
    <div className="flex flex-col gap-3">
      <div className="rounded-input bg-woori-tint p-4">
        <p className="mb-1 flex items-center gap-1.5 text-caption text-ink-sub"><Clock3 size={14} aria-hidden="true" />가장 바쁜 시간</p>
        <p className="text-body font-bold text-woori-deep">{peak.hour}시 <span className="mx-1 text-ink-mute">·</span> {formatMetric(peak[metric], metric)}</p>
      </div>
      <ol className="flex flex-col gap-2" aria-label="시간대별 매장 매출 (기간 합계)">
        {hours.map((hour) => (
          <li key={hour.hour} className="grid grid-cols-[2.5rem_1fr_6.5rem] items-center gap-3">
            <span className={`text-caption ${hour.hour === peak.hour ? 'font-bold text-woori-deep' : 'text-ink-sub'}`}>{hour.hour}시</span>
            <div className="h-5 overflow-hidden rounded-md bg-surface-muted" aria-hidden="true">
              <div className={`h-full rounded-md motion-safe:transition-[width] motion-safe:duration-300 ${hour.hour === peak.hour ? 'bg-woori-deep' : 'bg-[#93c6e7]'}`} style={{ width: `${value(hour) / maximum * 100}%` }} />
            </div>
            <span className={`num text-right text-caption sm:text-label ${hour.hour === peak.hour ? 'font-bold text-woori-deep' : 'text-ink'}`}>{formatMetric(hour[metric], metric)}</span>
          </li>
        ))}
      </ol>
    </div>
  )
}

function PeriodSales({ buckets, groupBy, metric }) {
  const [active, setActive] = useState(null)
  const gradientId = `sales-area-${useId().replaceAll(':', '')}`
  const tooltipId = `${gradientId}-tooltip`
  const values = buckets.map((bucket) => (known(bucket[metric]) ? Number(bucket[metric]) : null))
  const ceiling = niceCeiling(Math.max(0, ...values.filter(known)))
  const points = buckets.map((bucket, index) => ({
    bucket,
    x: buckets.length === 1 ? 400 : 16 + index / (buckets.length - 1) * 768,
    y: values[index] == null ? null : 224 - values[index] / ceiling * 200,
  }))
  const drawn = points.filter((point) => point.y != null)
  const selected = active === null ? null : points[Math.min(active, points.length - 1)]
  const path = salesGapPath(points)
  const labels = [...new Set([0, Math.floor((buckets.length - 1) / 2), buckets.length - 1])]
  const last = buckets.length - 1
  const selectAtPointer = (event) => {
    const rect = event.currentTarget.getBoundingClientRect()
    const position = ((event.clientX - rect.left) / rect.width * 800 - 16) / 768
    setActive(Math.max(0, Math.min(last, Math.round(position * last))))
  }
  const missing = values.filter((value) => value == null).length

  return (
    <div className="flex flex-col gap-3">
      <div className="relative mt-2 pl-10 sm:pl-12">
        <div aria-hidden="true" className="absolute top-0 left-0 h-60 text-[10px] text-ink-sub sm:text-caption">
          {[1, 0.75, 0.5, 0.25, 0].map((ratio, index) => <span key={ratio} className="absolute -translate-y-1/2 whitespace-nowrap" style={{ top: `${24 + index * 50}px` }}>{axisLabel(ceiling * ratio, metric)}</span>)}
        </div>
        <div
          role="group"
          tabIndex={0}
          aria-label="매출 추이 그래프. 좌우 방향키로 칸을 옮겨 확인하세요."
          aria-describedby={selected ? tooltipId : undefined}
          onPointerMove={selectAtPointer}
          onPointerDown={(event) => {
            event.currentTarget.focus({ preventScroll: true })
            selectAtPointer(event)
          }}
          onPointerLeave={(event) => { if (event.pointerType === 'mouse') setActive(null) }}
          onFocus={() => setActive(last)}
          onBlur={() => setActive(null)}
          onKeyDown={(event) => {
            if (event.key === 'Escape') { setActive(null); return }
            if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return
            event.preventDefault()
            setActive((current) => (event.key === 'Home' ? 0 : event.key === 'End' ? last : Math.max(0, Math.min(last, (current ?? 0) + (event.key === 'ArrowRight' ? 1 : -1)))))
          }}
          className="relative h-64 touch-pan-y rounded-input outline-none focus-visible:ring-2 focus-visible:ring-woori-blue"
        >
          <svg aria-hidden="true" viewBox="0 0 800 240" preserveAspectRatio="none" className="h-60 w-full overflow-visible">
            <defs><linearGradient id={gradientId} x1="0" y1="0" x2="0" y2="1"><stop offset="0%" stopColor="var(--color-woori-blue)" stopOpacity="0.25" /><stop offset="100%" stopColor="var(--color-woori-blue)" stopOpacity="0.02" /></linearGradient></defs>
            {[24, 74, 124, 174, 224].map((y) => <line key={y} x1="0" x2="800" y1={y} y2={y} stroke="var(--color-line)" strokeDasharray="4 5" />)}
            {missing === 0 && drawn.length > 1 && <path d={`${path} L ${drawn.at(-1).x} 224 L ${drawn[0].x} 224 Z`} fill={`url(#${gradientId})`} />}
            <path d={path} fill="none" stroke="var(--color-woori-blue)" strokeWidth="3" strokeLinejoin="miter" strokeLinecap="square" vectorEffect="non-scaling-stroke" />
            {drawn.length <= 31 && drawn.map((point) => <circle key={point.x} cx={point.x} cy={point.y} r="3" fill="var(--color-woori-blue)" vectorEffect="non-scaling-stroke" />)}
            {selected && <>
              <line x1={selected.x} x2={selected.x} y1="14" y2="224" stroke="var(--color-woori-blue)" strokeDasharray="4 4" />
              {selected.y != null && <circle cx={selected.x} cy={selected.y} r="5" fill="var(--color-woori-blue)" stroke="white" strokeWidth="2" />}
            </>}
          </svg>
          {selected && (
            <div id={tooltipId} role="tooltip" className="pointer-events-none absolute top-0 z-10 w-44 -translate-x-1/2 rounded-input bg-ink px-3 py-2.5 text-caption text-white shadow-lg" style={{ left: `clamp(88px, ${selected.x / 8}%, calc(100% - 88px))` }}>
              <p className="mb-1 font-bold">{salesBucketLabel(selected.bucket, groupBy)}</p>
              <p>매출 <span className="num font-bold">{formatSalesWon(selected.bucket.salesAmount)}</span></p>
              <p>주문 <span className="num font-bold">{formatSalesCount(selected.bucket.orderCount)}</span></p>
            </div>
          )}
        </div>
        <div aria-hidden="true" className="flex justify-between text-[11px] text-ink-sub">{labels.map((index) => <span key={index}>{salesBucketLabel(buckets[index], groupBy)}</span>)}</div>
      </div>
      {missing > 0 && <p className="text-caption text-ink-sub">선이 끊긴 곳은 받은 판매 자료가 없는 {groupBy === 'DAY' ? '날' : '기간'}이에요 ({missing}칸). 0원으로 그리지 않아요.</p>}
      <table className="sr-only"><caption>매출 추이</caption><thead><tr><th>기간</th><th>매출</th><th>주문</th></tr></thead><tbody>{buckets.map((bucket) => <tr key={bucket.start}><td>{salesBucketLabel(bucket, groupBy)}</td><td>{formatSalesWon(bucket.salesAmount)}</td><td>{formatSalesCount(bucket.orderCount)}</td></tr>)}</tbody></table>
    </div>
  )
}

/** 매출 추이 (UF-17 2단계). trend 는 서버가 groupBy 단위로 묶은 값이다. */
export default function SalesTrend({ data, groupBy, onGroupByChange, loading }) {
  const [metric, setMetric] = useState('salesAmount')
  const buckets = data?.trend ?? []
  const empty = !buckets.some((bucket) => known(bucket.salesAmount))
  return (
    <Card tone="line" gap="gap-4" pad="p-4 sm:p-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <H2><span className="flex items-center gap-2"><TrendingUp size={19} className="text-woori-blue" aria-hidden="true" />매출 추이</span></H2>
        <div className="w-32"><SalesViewControl label="매출 추이 표시 기준" value={metric} onChange={setMetric} items={METRICS} /></div>
      </div>
      <SalesViewControl label="매출 추이 단위" value={groupBy} onChange={onGroupByChange} items={SALES_GROUP_BY_ITEMS.map((item) => ({ ...item,
        label: <span className="flex items-center justify-center gap-2">{item.value === 'HOUR' ? <Clock3 size={17} aria-hidden="true" /> : <CalendarDays size={17} aria-hidden="true" />}{item.label}</span>,
      }))} />
      {loading ? <SalesLoading label="매출 추이를 조회 중이에요" />
        : empty ? <p role="status" className="py-16 text-center text-label text-ink-sub">선택한 기간에 받은 판매 자료가 없어요.</p>
          : groupBy === 'HOUR' ? <HourlySales buckets={buckets} metric={metric} />
            : <PeriodSales key={`${data.from}-${data.to}-${groupBy}`} buckets={buckets} groupBy={groupBy} metric={metric} />}
      <p className="border-t border-line pt-3 text-caption text-ink-sub">
        매출은 할인을 뺀 결제 금액에서 취소분을 뺀 순매출이에요.{groupBy === 'HOUR' ? ' 시간대는 선택한 기간 동안의 시간별 합계예요.' : ' 날짜는 선택한 기간의 일별 매출이에요.'}
      </p>
    </Card>
  )
}
