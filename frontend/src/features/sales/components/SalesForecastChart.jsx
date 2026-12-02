import { useEffect, useId, useRef, useState } from 'react'
import { curveSalesPath, formatSalesDate, indexAtX } from '@/features/sales/analytics'
import { forecastChartRows, forecastSegments, forecastValueKnown } from '@/features/sales/forecastModel'
import { formatCashflowAmount } from '@/utils/format'
import { won } from '@/lib/format'

const H = 260
const PAD = { top: 28, right: 16, bottom: 28, left: 44 }
const GAP = 10
const PREDICTED = '#E5693A'

function niceScale(values) {
  if (!values.length) return { lo: 0, hi: 1, ticks: [] }
  const min = Math.min(...values), max = Math.max(...values)
  const raw = (max - min) / 4 || Math.max(Math.abs(max) / 4, 1)
  const mag = 10 ** Math.floor(Math.log10(raw))
  const step = [1, 2, 2.5, 5, 10].map((m) => m * mag).find((s) => s >= raw)
  const lo = Math.floor(min / step) * step
  const hi = Math.max(lo + step, Math.ceil(max / step) * step)
  const ticks = []
  for (let v = lo; v <= hi + step / 2; v += step) ticks.push(v)
  return { lo, hi, ticks }
}

/** 미확보 날짜와 실제/예측 경계에서 선을 끊고, 제공되지 않은 오차 범위를 만들지 않는다. */
export default function SalesForecastChart({ model }) {
  const rows = forecastChartRows(model)
  const boxRef = useRef(null)
  const pointerFocus = useRef(false)
  const [width, setWidth] = useState(720)
  const [active, setActive] = useState(null)
  const uid = useId().replaceAll(':', '')
  useEffect(() => {
    const ro = new ResizeObserver(([entry]) => setWidth(Math.max(200, Math.round(entry.contentRect.width))))
    ro.observe(boxRef.current)
    return () => ro.disconnect()
  }, [])
  const values = rows.filter((d) => forecastValueKnown(d.amount)).map((d) => Number(d.amount))
  const { lo, hi, ticks } = niceScale(values)
  const innerW = width - PAD.left - PAD.right - GAP, innerH = H - PAD.top - PAD.bottom
  const step = rows.length > 1 ? innerW / (rows.length - 1) : 0
  const x = (i) => PAD.left + GAP + (rows.length > 1 ? i * step : innerW / 2)
  const y = (v) => PAD.top + innerH - (Number(v) - lo) / (hi - lo) * innerH
  const points = rows.map((d, i) => ({ ...d, x: x(i), y: forecastValueKnown(d.amount) ? y(d.amount) : null }))
  const segments = forecastSegments(points)
  const todayIndex = rows.findIndex((d) => d.date === model.today)
  const initial = Math.max(0, todayIndex)
  const labels = [...new Set([0, todayIndex, rows.length - 1].filter((i) => i >= 0 && i < rows.length))].sort((a, b) => a - b)
  const sel = active == null ? null : points[active]
  const pick = (clientX) => setActive(indexAtX(clientX - boxRef.current.getBoundingClientRect().left, { start: x(0), step, count: rows.length }))
  return <figure className="m-0 flex flex-col gap-3">
    <div className="flex flex-wrap gap-x-4 gap-y-1 text-caption text-ink-sub" aria-hidden="true"><span>━ 실제 매출</span><span style={{ color: PREDICTED }}>┄ 예상 판매액</span></div>
    <div ref={boxRef} role="group" tabIndex={0} aria-label="날짜별 실제 매출·예상 판매액 그래프. 좌우 방향키로 날짜를 확인하세요."
      onPointerMove={(e) => pick(e.clientX)} onPointerDown={(e) => { pointerFocus.current = true; pick(e.clientX) }} onPointerLeave={(e) => { if (e.pointerType === 'mouse') setActive(null) }}
      onFocus={() => { if (pointerFocus.current) { pointerFocus.current = false; return } setActive(initial) }} onBlur={() => { pointerFocus.current = false; setActive(null) }}
      onKeyDown={(e) => { if (e.key === 'Escape') setActive(null); if (['ArrowLeft', 'ArrowRight'].includes(e.key)) { e.preventDefault(); setActive((v) => Math.max(0, Math.min(rows.length - 1, (v ?? initial) + (e.key === 'ArrowRight' ? 1 : -1)))) } }}
      className="relative touch-pan-y rounded-input outline-none focus-visible:ring-2 focus-visible:ring-woori-blue" style={{ minHeight: H }}>
      {values.length === 0 ? <p className="py-20 text-center text-caption text-ink-sub">표시할 실제 매출·전체 메뉴 예측이 없어요. 빠진 날짜를 0원으로 그리지 않아요.</p> : <svg aria-hidden="true" width={width} height={H} className="block overflow-visible">
        <defs><linearGradient id={`${uid}-area`} x1="0" y1="0" x2="0" y2="1"><stop offset="0%" stopColor="var(--color-woori-blue)" stopOpacity="0.22" /><stop offset="100%" stopColor="var(--color-woori-blue)" stopOpacity="0" /></linearGradient></defs>
        {ticks.map((v) => <g key={v}><line x1={PAD.left + GAP / 2} x2={width - PAD.right} y1={y(v)} y2={y(v)} stroke="var(--color-line)" /><text x={PAD.left - 8} y={y(v)} dy="0.32em" textAnchor="end" fontSize="11" fill="var(--color-ink-sub)">{won(v / 10000)}만</text></g>)}
        {segments.map((segment, i) => <g key={`line-${i}`}>
          {segment[0].kind === 'actual' && segment.length > 1 && <path d={`${curveSalesPath(segment)} L ${segment.at(-1).x} ${PAD.top + innerH} L ${segment[0].x} ${PAD.top + innerH} Z`} fill={`url(#${uid}-area)`} />}
          <path d={curveSalesPath(segment)} fill="none" stroke={segment[0].kind === 'actual' ? 'var(--color-woori-blue)' : PREDICTED} strokeWidth="2.5" strokeDasharray={segment[0].kind === 'forecast' ? '7 5' : undefined} />
          {segment.length === 1 && <circle cx={segment[0].x} cy={segment[0].y} r="3" fill={segment[0].kind === 'actual' ? 'var(--color-woori-blue)' : PREDICTED} />}
        </g>)}
        {todayIndex >= 0 && <g><line x1={x(todayIndex)} x2={x(todayIndex)} y1={PAD.top - 8} y2={PAD.top + innerH} stroke="var(--color-woori-deep)" strokeOpacity="0.35" /><text x={x(todayIndex)} y={14} textAnchor="middle" fontSize="11" fill="var(--color-woori-deep)">오늘</text></g>}
        {sel && <g><line x1={sel.x} x2={sel.x} y1={PAD.top} y2={PAD.top + innerH} stroke="var(--color-ink-sub)" strokeDasharray="3 3" />{sel.y != null && <circle cx={sel.x} cy={sel.y} r="4" fill="white" stroke={sel.kind === 'actual' ? 'var(--color-woori-blue)' : PREDICTED} strokeWidth="2" />}</g>}
        {labels.map((i) => <text key={i} x={x(i)} y={H - 6} textAnchor={i === 0 ? 'start' : i === rows.length - 1 ? 'end' : 'middle'} fontSize="11" fill="var(--color-ink-sub)">{formatSalesDate(rows[i].date)}</text>)}
      </svg>}
      {sel && <div role="tooltip" className="pointer-events-none absolute top-1 z-10 w-44 -translate-x-1/2 rounded-input bg-ink px-3 py-2.5 text-caption text-white shadow-lg" style={{ left: Math.min(Math.max(sel.x, 92), width - 92) }}><p className="mb-1 font-bold">{formatSalesDate(sel.date)} · {sel.kind === 'actual' ? '실제' : '예상'}</p><p>{formatCashflowAmount(sel.amount)}</p>{sel.kind === 'forecast' && sel.amount == null && <p>메뉴 {sel.receivedMenus}/{sel.expectedMenus}개 확보</p>}</div>}
    </div>
    <p className="text-caption text-ink-sub">선이 끊긴 날짜는 자료 미확보예요. 전체 메뉴 예측이 없는 날은 부분 합계를 그래프에 그리지 않아요.</p>
    <table className="sr-only"><caption>날짜별 실제 매출·예상 판매액</caption><thead><tr><th>날짜</th><th>구분</th><th>금액</th></tr></thead><tbody>{rows.map((d) => <tr key={d.date}><td>{d.date}</td><td>{d.kind === 'actual' ? '실제' : '예상'}</td><td>{formatCashflowAmount(d.amount)}</td></tr>)}</tbody></table>
  </figure>
}
