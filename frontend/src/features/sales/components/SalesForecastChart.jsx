import { useEffect, useId, useRef, useState } from 'react'
import { curveSalesPath, formatSalesDate, indexAtX } from '@/features/sales/analytics'
import { won } from '@/lib/format'

const H = 260 // 그래프 높이 (px)
const PAD = { top: 28, right: 16, bottom: 28, left: 44 }
const GAP = 10 // 세로축 글자와 첫 점 사이 여백
const DOW = ['일', '월', '화', '수', '목', '금', '토']
// AI 예측 색 — 실제 매출(파랑)과 한눈에 구분되게 주황. 테마의 warning · danger 는 '주의' 뜻이라 쓰지 않고 이 그래프에서만 쓴다
const AI = '#E5693A'
const AI_BG = '#FFF6F1'
const dowOf = (date) => new Date(date + 'T12:00:00Z').getUTCDay()

/** 축 눈금 — 최솟값 · 최댓값을 보기 좋은 간격(5만 · 10만 …)으로 감싼다. 0부터 시작하지 않아 흐름이 크게 보인다 */
function niceScale(min, max, count = 4) {
  const raw = (max - min) / count || 1
  const mag = 10 ** Math.floor(Math.log10(raw))
  const step = [1, 2, 2.5, 5, 10].map((m) => m * mag).find((s) => s >= raw)
  const lo = Math.floor(min / step) * step
  const hi = Math.ceil(max / step) * step
  const ticks = []
  for (let v = lo; v <= hi + step / 2; v += step) ticks.push(v)
  return { lo, hi, ticks }
}

/**
 * 월말 예상 매출 그래프 (곡선) — 실제 매출(파란 실선 + 옅은 면) · AI 예측(주황 점선) · 예측 범위(주황 띠), 기준일(오늘) 표시
 *   화면 폭을 재서 그 크기로 그린다 (늘려 그리지 않아 점 · 글자가 찌그러지지 않는다)
 *   마우스 · 터치 · ← → 키로 날짜별 값을 본다. 화면 읽기 프로그램용 표를 함께 둔다
 * @param model forecastMonthEnd() 결과
 */
export default function SalesForecastChart({ model }) {
  const { actual, forecast } = model
  const rows = [...actual.map((d) => ({ ...d, kind: 'actual' })), ...forecast.map((d) => ({ ...d, kind: 'forecast' }))]
  const boxRef = useRef(null)
  const [width, setWidth] = useState(720)
  const [active, setActive] = useState(null)
  const pointerFocus = useRef(false) // 눌러서 들어온 초점이면 onFocus 가 누른 날짜를 덮어쓰지 않게
  const uid = useId().replaceAll(':', '')

  useEffect(() => {
    const el = boxRef.current
    if (!el) return undefined
    const ro = new ResizeObserver(([entry]) => setWidth(Math.max(280, Math.round(entry.contentRect.width))))
    ro.observe(el)
    return () => ro.disconnect()
  }, [])

  const values = rows.flatMap((d) => [d.amount, d.lower ?? d.amount, d.upper ?? d.amount])
  const { lo, hi, ticks } = niceScale(Math.min(...values), Math.max(...values))
  const innerW = width - PAD.left - PAD.right - GAP
  const innerH = H - PAD.top - PAD.bottom
  const step = rows.length > 1 ? innerW / (rows.length - 1) : 0
  const x = (i) => PAD.left + GAP + (rows.length > 1 ? i * step : innerW / 2)
  const y = (v) => PAD.top + innerH - ((v - lo) / (hi - lo || 1)) * innerH
  const points = rows.map((d, i) => ({ ...d, x: x(i), y: y(d.amount) }))
  const nA = actual.length
  const today = points[nA - 1]
  const actualPts = points.slice(0, nA)
  const forecastPts = [today, ...points.slice(nA)]
  // 곡선은 값을 넘지 않는 monotone 곡선 (analytics.curveSalesPath)
  const area = `${curveSalesPath(actualPts)} L ${today.x} ${PAD.top + innerH} L ${actualPts[0].x} ${PAD.top + innerH} Z`
  const band = forecast.length
    ? `${curveSalesPath([{ x: today.x, y: today.y }, ...forecast.map((d, i) => ({ x: x(nA + i), y: y(d.upper) }))])} ${curveSalesPath([...forecast.map((d, i) => ({ x: x(nA + i), y: y(d.lower) })).reverse(), { x: today.x, y: today.y }], false)} Z`
    : ''
  // 아래 날짜: 첫날 · 기준일(오늘) · 마지막 날은 꼭 넣고, 매주 일요일은 자리가 있을 때만 (겹치면 일요일을 뺀다)
  const must = new Set([0, nA - 1, rows.length - 1])
  const xLabels = [...must, ...points.map((p, i) => (dowOf(p.date) === 0 ? i : null)).filter((i) => i !== null && !must.has(i))]
    .sort((a, b) => a - b)
    .filter((i, k, arr) => must.has(i) || arr.every((j) => j === i || !must.has(j) || Math.abs(x(i) - x(j)) > 44))
    .filter((i, k, arr) => k === 0 || must.has(i) || x(i) - x(arr[k - 1]) > 44)
  const sel = active === null ? null : points[active]
  const pick = (clientX) => {
    const rect = boxRef.current.getBoundingClientRect()
    // 그릴 때와 같은 기준: 첫 점 x = PAD.left + GAP (x(0)), 간격 = step
    setActive(indexAtX(clientX - rect.left, { start: x(0), step, count: rows.length }))
  }

  return (
    <figure className="m-0 flex flex-col gap-3">
      <div className="flex flex-wrap items-center gap-x-4 gap-y-1 text-caption text-ink-sub" aria-hidden="true">
        <span className="flex items-center gap-1.5"><span className="h-[3px] w-5 rounded-full bg-woori-blue" />실제 매출</span>
        <span className="flex items-center gap-1.5"><span className="w-5 border-t-[3px] border-dashed" style={{ borderColor: AI }} />AI 예측</span>
        <span className="flex items-center gap-1.5"><span className="h-3 w-5 rounded-sm" style={{ background: AI, opacity: 0.18 }} />예측 범위</span>
      </div>
      <div
        ref={boxRef}
        role="group"
        tabIndex={0}
        aria-label="날짜별 실제 · 예상 매출 그래프. 좌우 방향키로 날짜를 확인하세요."
        onPointerMove={(e) => pick(e.clientX)}
        onPointerDown={(e) => { pointerFocus.current = true; pick(e.clientX) }}
        onPointerLeave={(e) => { if (e.pointerType === 'mouse') setActive(null) }}
        // 키보드(Tab)로 들어왔을 때만 기준일을 고른다. 눌러서 들어온 초점이면 누른 날짜를 그대로 둔다
        onFocus={() => { if (pointerFocus.current) { pointerFocus.current = false; return } setActive(nA - 1) }}
        onBlur={() => { pointerFocus.current = false; setActive(null) }}
        onKeyDown={(e) => {
          if (e.key === 'Escape') { setActive(null); return }
          if (!['ArrowLeft', 'ArrowRight'].includes(e.key)) return
          e.preventDefault()
          setActive((c) => Math.max(0, Math.min(rows.length - 1, (c ?? nA - 1) + (e.key === 'ArrowRight' ? 1 : -1))))
        }}
        className="relative touch-pan-y rounded-input outline-none focus-visible:ring-2 focus-visible:ring-woori-blue"
        style={{ height: H }}
      >
        <svg aria-hidden="true" width={width} height={H} className="block overflow-visible">
          <defs>
            <linearGradient id={`${uid}-area`} x1="0" y1="0" x2="0" y2="1">
              <stop offset="0%" stopColor="var(--color-woori-blue)" stopOpacity="0.22" />
              <stop offset="100%" stopColor="var(--color-woori-blue)" stopOpacity="0" />
            </linearGradient>
          </defs>
          {/* 예상 구간 배경 */}
          {forecast.length > 0 && <rect x={today.x} y={PAD.top - 8} width={x(rows.length - 1) - today.x + PAD.right} height={innerH + 8} fill={AI_BG} rx="6" />}
          {/* 가로 눈금 */}
          {ticks.map((v) => (
            <g key={v}>
              <line x1={PAD.left + GAP / 2} x2={width - PAD.right} y1={y(v)} y2={y(v)} stroke="var(--color-line)" strokeWidth="1" />
              <text x={PAD.left - 8} y={y(v)} dy="0.32em" textAnchor="end" fontSize="11" fill="var(--color-ink-sub)">{won(v / 10000)}만</text>
            </g>
          ))}
          <path d={area} fill={`url(#${uid}-area)`} />
          {band && <path d={band} fill={AI} fillOpacity="0.16" />}
          <path d={curveSalesPath(actualPts)} fill="none" stroke="var(--color-woori-blue)" strokeWidth="2.5" strokeLinecap="round" />
          {forecast.length > 0 && <path d={curveSalesPath(forecastPts)} fill="none" stroke={AI} strokeWidth="2.5" strokeDasharray="7 5" strokeLinecap="round" />}
          {/* 오늘(기준일) */}
          <line x1={today.x} x2={today.x} y1={PAD.top - 8} y2={PAD.top + innerH} stroke="var(--color-woori-deep)" strokeOpacity="0.35" />
          <g transform={`translate(${today.x}, ${PAD.top - 16})`}>
            <rect x="-17" y="-9" width="34" height="18" rx="9" fill="var(--color-woori-deep)" />
            <text textAnchor="middle" dy="0.35em" fontSize="11" fontWeight="700" fill="white">오늘</text>
          </g>
          <circle cx={today.x} cy={today.y} r="4.5" fill="white" stroke="var(--color-woori-blue)" strokeWidth="2.5" />
          {/* 선택한 날 */}
          {sel && <>
            <line x1={sel.x} x2={sel.x} y1={PAD.top} y2={PAD.top + innerH} stroke="var(--color-ink-sub)" strokeOpacity="0.4" strokeDasharray="3 3" />
            <circle cx={sel.x} cy={sel.y} r="5" fill={sel.kind === 'actual' ? 'var(--color-woori-blue)' : 'white'} stroke={sel.kind === 'actual' ? 'white' : AI} strokeWidth="2.5" />
          </>}
          {/* 아래 날짜 */}
          {xLabels.map((i) => (
            <text key={i} x={x(i)} y={H - 6} textAnchor={i === 0 ? 'start' : i === rows.length - 1 ? 'end' : 'middle'} fontSize="11" fill={i === nA - 1 ? 'var(--color-woori-deep)' : 'var(--color-ink-sub)'} fontWeight={i === nA - 1 ? 700 : 400}>
              {formatSalesDate(rows[i].date)}
            </text>
          ))}
        </svg>
        {sel && (
          <div role="tooltip" className="pointer-events-none absolute top-1 z-10 w-44 -translate-x-1/2 rounded-input bg-ink px-3 py-2.5 text-caption text-white shadow-lg" style={{ left: Math.min(Math.max(sel.x, 92), width - 92) }}>
            <p className="mb-1 font-bold">{formatSalesDate(sel.date)} ({DOW[dowOf(sel.date)]}) · {sel.kind === 'actual' ? '실제' : 'AI 예측'}</p>
            <p className="num">{won(sel.amount)}원</p>
            {sel.kind === 'forecast' && <p className="num mt-0.5 text-white/70">범위 {won(sel.lower)}~{won(sel.upper)}원</p>}
          </div>
        )}
      </div>
      <table className="sr-only">
        <caption>날짜별 실제 · 예상 매출</caption>
        <thead><tr><th>날짜</th><th>구분</th><th>매출</th><th>예상 범위</th></tr></thead>
        <tbody>{rows.map((d) => <tr key={d.date}><td>{d.date}</td><td>{d.kind === 'actual' ? '실제' : '예상'}</td><td>{won(d.amount)}원</td><td>{d.kind === 'forecast' ? `${won(d.lower)}~${won(d.upper)}원` : ''}</td></tr>)}</tbody>
      </table>
    </figure>
  )
}
