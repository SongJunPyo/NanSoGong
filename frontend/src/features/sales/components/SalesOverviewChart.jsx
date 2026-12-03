import { useState } from 'react'
import { formatSalesCount, formatSalesWon, salesGapPath } from '../salesModel'
import { formatSalesDate } from '../analytics'
import SalesLoading from './SalesLoading'

const WEEKDAYS = ['월', '화', '수', '목', '금', '토', '일']

export default function SalesOverviewChart({ data, trend, view, loading, error, onRetry }) {
  const [active, setActive] = useState(null)
  const [metric, setMetric] = useState('salesAmount')
  const average = view === 'WEEKDAY' || view === 'HOUR_AVERAGE'
  const source = view === 'YEAR' ? [
    { label: `${data?.comparison?.to?.slice(0, 4) ?? '지난'}년`, ...data?.comparison?.totals },
    { label: `${data?.to?.slice(0, 4) ?? '이번'}년`, ...data?.totals },
  ] : (view === 'WEEKDAY' ? data?.overview?.weekdayAverages : view === 'HOUR_AVERAGE' ? data?.overview?.hourAverages : trend?.trend) ?? []
  const buckets = source.map((bucket) => ({ ...bucket, label: bucket.label ?? (bucket.weekday ? `${WEEKDAYS[bucket.weekday - 1]}요일` : bucket.hour != null ? `${String(bucket.hour).padStart(2, '0')}:00` : view === 'MONTH' ? `${Number(bucket.start?.slice(0, 4))}.${Number(bucket.start?.slice(5, 7))}월` : view === 'WEEK' ? `${formatSalesDate(bucket.start)} 주` : formatSalesDate(bucket.start)) }))
  const format = (value) => metric === 'salesAmount' ? formatSalesWon(value) : formatSalesCount(value)
  const max = Math.max(1, ...buckets.map((bucket) => Number(bucket[metric] ?? 0)))
  const selected = active == null ? null : buckets[active]
  const line = view === 'MONTH' || view === 'DAY'
  const points = buckets.map((bucket, index) => ({ x: (index + 0.5) / buckets.length * 800, y: bucket[metric] == null ? null : 210 - Number(bucket[metric]) / max * 180 }))
  return <section aria-label="매출 추이" className="min-w-0 py-3">
    <div className="mb-2 flex items-center justify-between gap-3"><p className="text-caption text-ink-sub">{average ? '받은 날짜 기준 평균' : '기간별 매출 추이'}</p><div role="group" aria-label="그래프 표시 기준" className="flex gap-1">{[{ value: 'salesAmount', label: '금액' }, { value: 'orderCount', label: '건수' }].map((item) => <button key={item.value} type="button" aria-pressed={metric === item.value} onClick={() => setMetric(item.value)} className={`min-h-11 rounded-lg px-3 text-caption ${metric === item.value ? 'font-bold text-woori-deep' : 'text-ink-sub'}`}>{item.label}</button>)}</div></div>
    {loading ? <SalesLoading label="매출 추이를 조회 중이에요" /> : error ? <div role="alert" className="rounded-input bg-danger-bg p-4 text-caption text-danger">{error.message}<button type="button" onClick={onRetry} className="ml-2 min-h-11 font-bold underline">다시 조회</button></div> : !buckets.some((bucket) => bucket[metric] != null) ? <p role="status" className="py-20 text-center text-label text-ink-sub">이 기간에 받은 판매 자료가 없어요.</p> : <>
      <div aria-live="polite" className="flex min-h-14 flex-wrap items-center justify-end gap-x-4 gap-y-1 text-label">
        {selected ? <><span className="text-ink-sub">{selected.label}</span><strong className="num text-woori-deep">{format(selected[metric])}</strong></> : <p className="text-caption text-ink-mute">막대나 날짜를 누르면 값을 확인할 수 있어요.</p>}
      </div>
      <div className="overflow-x-auto pb-2">
        <div className="relative" style={{ minWidth: buckets.length > 14 ? buckets.length * 26 : undefined }}>
          {line && <svg aria-hidden="true" viewBox="0 0 800 230" preserveAspectRatio="none" className="pointer-events-none absolute inset-x-0 top-0 h-60 w-full"><line x1="0" x2="800" y1="210" y2="210" stroke="#d9dce2" /><path d={salesGapPath(points)} fill="none" stroke="#2879f5" strokeWidth="3" vectorEffect="non-scaling-stroke" />{points.filter((point) => point.y != null).map((point) => <circle key={point.x} cx={point.x} cy={point.y} r="4" fill="#2879f5" />)}</svg>}
          <div className="flex h-[280px] items-stretch border-b border-line">
            {buckets.map((bucket, index) => <button key={`${bucket.label}:${index}`} type="button" aria-label={`${bucket.label} ${format(bucket[metric])}`} onClick={() => setActive(index)} onFocus={() => setActive(index)} onPointerEnter={() => setActive(index)} className="group flex min-w-0 flex-1 flex-col justify-end rounded-t-lg px-1 text-center focus-visible:outline-2 focus-visible:outline-woori-blue">
              <span className="flex h-60 items-end justify-center pb-[21px]" aria-hidden="true">{!line && bucket[metric] != null && <span className={`w-full max-w-16 rounded-t-lg ${active === index || index === buckets.length - 1 ? 'bg-[#2879f5]' : 'bg-[#d5d8dd] group-hover:bg-[#8eb9fc]'}`} style={{ height: Number(bucket[metric]) === 0 ? 3 : `${Math.max(1, Number(bucket[metric]) / max * 90)}%` }} />}{bucket[metric] == null && <span className="text-caption text-ink-mute">—</span>}</span>
              <span className="flex h-10 items-center justify-center whitespace-nowrap text-[10px] text-ink-sub sm:text-caption">{buckets.length > 14 && index % 2 ? '' : bucket.label}</span>
            </button>)}
          </div>
        </div>
      </div>
      <div className="sr-only"><table><caption>{average ? '평균 매출 추이' : '매출 추이'}</caption><thead><tr><th>기간</th><th>매출</th><th>주문</th></tr></thead><tbody>{buckets.map((bucket, index) => <tr key={index}><td>{bucket.label}</td><td>{formatSalesWon(bucket.salesAmount)}</td><td>{formatSalesCount(bucket.orderCount)}</td></tr>)}</tbody></table></div>
    </>}
  </section>
}
