import { useEffect, useId, useRef, useState } from 'react'
import { formatSalesCount, formatSalesWon, salesGapPath } from '../salesModel'
import { formatSalesDate } from '../analytics'
import SalesLoading from './SalesLoading'
import { overviewBusinessHours, overviewPeakIndex } from '../overviewModel'

const WEEKDAYS = ['월', '화', '수', '목', '금', '토', '일']

export default function SalesOverviewChart({ data, trend, store, range, view, loading, error, onRetry, controls }) {
  const [active, setActive] = useState(null)
  const [metric, setMetric] = useState('salesAmount')
  const [allHours, setAllHours] = useState(false)
  const plot = useRef(null)
  const viewport = useRef(null)
  const tooltipId = useId()
  useEffect(() => {
    const close = () => setActive(null)
    window.addEventListener('resize', close)
    return () => window.removeEventListener('resize', close)
  }, [])
  const average = view === 'WEEKDAY' || view === 'HOUR_AVERAGE'
  const source = view === 'YEAR' ? [
    { label: `${data?.comparison?.to?.slice(0, 4) ?? '지난'}년`, ...data?.comparison?.totals },
    { label: `${data?.to?.slice(0, 4) ?? '이번'}년`, ...data?.totals },
  ] : (view === 'WEEKDAY' ? data?.overview?.weekdayAverages : view === 'HOUR_AVERAGE' ? data?.overview?.hourAverages : trend?.trend) ?? []
  const hourly = view === 'HOUR' || view === 'HOUR_AVERAGE'
  const businessHours = overviewBusinessHours(store, range)
  const limitedHours = hourly && businessHours.length < 24
  const visibleSource = limitedHours && !allHours
    ? businessHours.flatMap((hour) => source.filter((bucket) => bucket.hour != null && Number(bucket.hour) === hour)) : source
  const outsideSales = limitedHours && source.some((bucket) => !businessHours.includes(Number(bucket.hour)) && (Number(bucket.salesAmount ?? 0) !== 0 || Number(bucket.orderCount ?? 0) !== 0))
  const buckets = visibleSource.map((bucket) => ({ ...bucket, label: bucket.label ?? (bucket.weekday ? `${WEEKDAYS[bucket.weekday - 1]}요일` : bucket.hour != null ? `${String(bucket.hour).padStart(2, '0')}:00` : view === 'MONTH' ? `${Number(bucket.start?.slice(0, 4))}.${Number(bucket.start?.slice(5, 7))}월` : view === 'WEEK' ? `${formatSalesDate(bucket.start)} 주` : formatSalesDate(bucket.start)) }))
  const hasValues = source.some((bucket) => bucket[metric] != null)
  const format = (value) => metric === 'salesAmount' ? formatSalesWon(value) : formatSalesCount(value)
  const max = Math.max(1, ...buckets.map((bucket) => Number(bucket[metric] ?? 0)))
  const defaultIndex = view === 'HOUR' || view === 'HOUR_AVERAGE' ? overviewPeakIndex(buckets, metric) : buckets.length - 1
  const selectedIndex = active?.index ?? defaultIndex
  const selected = active == null ? null : buckets[active.index]
  const line = ['DAY', 'WEEK', 'MONTH'].includes(view)
  const points = buckets.map((bucket, index) => ({ x: (index + 0.5) / buckets.length * 800, y: bucket[metric] == null ? null : 210 - Number(bucket[metric]) / max * 180 }))
  const activate = (index, button) => {
    const bounds = plot.current.getBoundingClientRect()
    const visible = viewport.current.getBoundingClientRect()
    const rect = button.getBoundingClientRect()
    const marker = line ? plot.current.querySelector(`[data-chart-point="${index}"]`) : button.querySelector('[data-chart-bar]')
    const width = Math.min(176, visible.width - 16)
    const markerTop = marker?.getBoundingClientRect().top ?? rect.bottom - 60
    const anchor = rect.left + rect.width / 2 - bounds.left
    const left = Math.max(width / 2 + 8, Math.min(visible.width - width / 2 - 8, anchor))
    setActive({ index, width, left, arrow: Math.max(8, Math.min(width - 8, anchor - left + width / 2)), top: Math.max(56, markerTop - bounds.top) - 8 })
  }
  return <section aria-label="매출 추이" className="min-w-0 py-3">
    <div className="mb-2 flex min-w-0 items-center justify-between gap-2">{controls}{average && <p className="sr-only">받은 날짜 기준 평균</p>}<div role="group" aria-label="그래프 표시 기준" className="ml-auto flex shrink-0 gap-1">{[{ value: 'salesAmount', label: '금액' }, { value: 'orderCount', label: '건수' }].map((item) => <button key={item.value} type="button" aria-pressed={metric === item.value} onClick={() => { setMetric(item.value); setActive(null) }} className={`cursor-pointer transition-colors duration-150 hover:bg-woori-tint hover:text-woori-deep active:bg-woori-tint/70 focus-visible:bg-woori-tint min-h-11 rounded-lg px-2 text-caption sm:px-3 outline-offset-2 focus-visible:outline-2 focus-visible:outline-woori-blue ${metric === item.value ? 'font-bold text-woori-deep' : 'text-ink-sub'}`}>{item.label}</button>)}</div></div>
    {limitedHours && <div role="group" aria-label="시간대 표시 범위" className="segmented-control mb-1 inline-flex bg-surface-muted">
      {[{ value: false, label: '영업시간' }, { value: true, label: '전체 시간' }].map((item) => <button key={item.label} type="button" aria-pressed={allHours === item.value} onClick={() => { setAllHours(item.value); setActive(null) }} className={`text-caption ${allHours === item.value ? 'bg-white font-bold text-woori-deep' : 'text-ink-sub'}`}>{item.label}</button>)}
    </div>}
    {outsideSales && !allHours && <button type="button" onClick={() => { setAllHours(true); setActive(null) }} className="ml-2 min-h-8 text-caption font-bold text-woori-deep">영업시간 밖 매출 보기</button>}
    {loading ? <SalesLoading label="매출 추이를 조회 중이에요" /> : error ? <div role="alert" className="rounded-input bg-danger-bg p-4 text-caption text-danger">{error.message}<button type="button" onClick={onRetry} className="ml-2 min-h-11 font-bold underline">다시 조회</button></div> : !hasValues ? <p role="status" className="py-10 text-center text-label text-ink-sub">이 기간에 받은 판매 자료가 없어요.</p> : <>
      <div ref={plot} className="relative" onKeyDown={(event) => { if (event.key === 'Escape') setActive(null) }}>
      <div ref={viewport} className="overflow-hidden pt-10 pb-1" onPointerLeave={(event) => { if (event.pointerType === 'mouse') setActive(null) }}>
        <div className="relative w-full">
          {line && <svg aria-hidden="true" viewBox="0 0 800 230" preserveAspectRatio="none" className="pointer-events-none absolute inset-x-0 top-0 h-36 w-full"><line x1="0" x2="800" y1="210" y2="210" stroke="#d9dce2" /><path d={salesGapPath(points)} fill="none" stroke="#2879f5" strokeWidth="3" vectorEffect="non-scaling-stroke" />{points.map((point, index) => point.y != null && <circle key={point.x} data-chart-point={index} cx={point.x} cy={point.y} r={active?.index === index ? '5' : '4'} fill="#2879f5" />)}</svg>}
          <div className="flex h-[172px] items-stretch border-b border-line">
            {buckets.map((bucket, index) => <button key={`${bucket.label}:${index}`} type="button" aria-label={`${bucket.label} ${format(bucket[metric])}`} aria-describedby={active?.index === index ? tooltipId : undefined} onClick={(event) => activate(index, event.currentTarget)} onFocus={(event) => activate(index, event.currentTarget)} onBlur={() => setActive(null)} onPointerEnter={(event) => { if (event.pointerType === 'mouse') activate(index, event.currentTarget) }} className="group flex min-w-0 flex-1 flex-col justify-end rounded-t-lg px-0.5 text-center focus-visible:outline-2 focus-visible:outline-woori-blue">
              <span className="flex h-36 w-full items-end justify-center pb-[13px]" aria-hidden="true">{!line && bucket[metric] != null && <span data-chart-bar className={`w-full max-w-16 rounded-t-lg ${selectedIndex === index ? 'bg-[#2879f5]' : 'bg-[#d5d8dd]'}`} style={{ height: Number(bucket[metric]) === 0 ? 3 : `${Math.max(1, Number(bucket[metric]) / max * 90)}%` }} />}{bucket[metric] == null && <span className="text-caption text-ink-mute">—</span>}</span>
              <span className={`flex h-7 w-full items-center whitespace-nowrap text-[9px] text-ink-sub ${index === 0 ? 'justify-start' : index === buckets.length - 1 ? 'justify-end' : 'justify-center'}`}>{index === 0 || index === buckets.length - 1 || (hourly ? index % 3 === 0 : index % Math.max(1, Math.ceil(buckets.length / 7)) === 0) ? bucket.label : ''}</span>
            </button>)}
          </div>
        </div>
      </div>
      {selected && <div id={tooltipId} role="tooltip" className="pointer-events-none absolute z-10 -translate-x-1/2 -translate-y-full rounded-xl border border-line bg-white px-3 py-2 text-caption shadow-lg" style={{ left: active.left, top: active.top, width: active.width }}>
        <p className="text-ink-sub">{selected.label}</p><p className="num mt-0.5 break-words font-bold text-woori-deep">{format(selected[metric])}</p>
        <span aria-hidden="true" className="absolute -bottom-1 size-2 -translate-x-1/2 rotate-45 border-r border-b border-line bg-white" style={{ left: active.arrow }} />
      </div>}
      </div>
      <div className="sr-only"><table><caption>{average ? '평균 매출 추이' : '매출 추이'}</caption><thead><tr><th>기간</th><th>매출</th><th>주문</th></tr></thead><tbody>{buckets.map((bucket, index) => <tr key={index}><td>{bucket.label}</td><td>{formatSalesWon(bucket.salesAmount)}</td><td>{formatSalesCount(bucket.orderCount)}</td></tr>)}</tbody></table></div>
    </>}
  </section>
}
