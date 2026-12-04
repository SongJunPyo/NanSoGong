import { useState } from 'react'
import { salesGapPath } from '../salesModel'
import { diagnosisAxis, diagnosisDelta, diagnosisPeak, diagnosisTone, diagnosisValue, diagnosisVisibleHours, diagnosisWindow } from '../salesDiagnosisModel'

const LEFT = 48, RIGHT = 624, TOP = 58, BOTTOM = 220

export default function SalesDiagnosisChart({ hours, metric, totalChange, currentLabel, previousLabel }) {
  const [selectedHour, setSelectedHour] = useState(null)
  const visible = diagnosisVisibleHours(hours)
  const peak = diagnosisPeak(hours, totalChange)
  const selected = selectedHour == null ? peak : diagnosisWindow(hours, Math.min(22, selectedHour))
  const maximum = Math.max(1, ...visible.flatMap((bucket) => [bucket.current ?? 0, bucket.previous ?? 0]))
  const unit = 10 ** Math.floor(Math.log10(maximum))
  const ceiling = Math.ceil(maximum / unit) * unit
  const step = (RIGHT - LEFT) / Math.max(1, visible.length - 1)
  const x = (hour) => LEFT + (hour - visible[0].hour) * step
  const y = (value) => value == null ? null : BOTTOM - value / ceiling * (BOTTOM - TOP)
  const values = (key) => visible.map((bucket) => ({ x: x(bucket.hour), y: y(bucket[key]) }))
  const highlighted = selected && selected.start <= visible.at(-1).hour && selected.end >= visible[0].hour
  const tooltipX = highlighted ? Math.max(18, Math.min(82, x(selected.start + 0.5) / 640 * 100)) : 50
  const available = hours.some((bucket) => bucket.current != null || bucket.previous != null)
  if (!available) return <p role="status" className="py-12 text-center text-caption text-ink-sub">시간대별 매출 자료를 아직 받지 못했어요.</p>

  return <div className="relative pt-10">
    {highlighted && <div role="status" className="pointer-events-none absolute top-0 z-10 -translate-x-1/2 rounded-xl border border-line bg-white px-3 py-1.5 text-center shadow-sm" style={{ left: `${tooltipX}%` }}>
      <span className="block text-[11px] font-medium text-ink sm:text-caption">{selected.label}</span>
      <strong className={`block text-[13px] sm:text-label ${diagnosisTone(selected.delta)}`}>{diagnosisDelta(selected.delta, metric).replace(/[▲▼] /, '')}</strong>
      <span aria-hidden="true" className="absolute -bottom-1.5 left-1/2 size-3 -translate-x-1/2 rotate-45 border-r border-b border-line bg-white" />
    </div>}
    <svg viewBox="0 0 640 255" className="block w-full overflow-visible" role="group" aria-label={`${metric === 'salesAmount' ? '매출' : '주문 수'} 시간대별 비교. 파란 선은 분석 기간, 회색 선은 비교 기간이에요.`}>
      {highlighted && <rect x={Math.max(LEFT, x(selected.start) - step / 2)} y={TOP - 8} width={Math.min(RIGHT, x(selected.end - 1) + step / 2) - Math.max(LEFT, x(selected.start) - step / 2)} height={BOTTOM - TOP + 8} fill="#eaf6ff" />}
      {[ceiling, ceiling / 2, 0].map((tick) => <g key={tick} aria-hidden="true">
        <line x1={LEFT} x2={RIGHT} y1={y(tick)} y2={y(tick)} stroke="#e5e7eb" />
        <text x={LEFT - 10} y={y(tick) + 4} textAnchor="end" fill="#6b7380" fontSize="13">{diagnosisAxis(tick, metric)}</text>
      </g>)}
      <line x1={LEFT} x2={LEFT} y1={TOP} y2={BOTTOM} stroke="#b4b9c0" aria-hidden="true" />
      <path d={salesGapPath(values('previous'))} fill="none" stroke="#a4a8ac" strokeWidth="2.5" aria-hidden="true" />
      <path d={salesGapPath(values('current'))} fill="none" stroke="#087cc1" strokeWidth="3" aria-hidden="true" />
      {visible.map((bucket, index) => <g key={bucket.hour}>
        {bucket.previous != null && <circle cx={x(bucket.hour)} cy={y(bucket.previous)} r="3.7" fill="white" stroke="#a4a8ac" strokeWidth="2" aria-hidden="true" />}
        {bucket.current != null && <circle cx={x(bucket.hour)} cy={y(bucket.current)} r="4" fill="white" stroke="#087cc1" strokeWidth="2" aria-hidden="true" />}
        <rect x={x(bucket.hour) - step / 2} y={TOP} width={step} height={BOTTOM - TOP + 8} fill="transparent" role="button" tabIndex={0} aria-label={`${bucket.hour}시, 분석 기간 ${diagnosisValue(bucket.current, metric)}, 비교 기간 ${diagnosisValue(bucket.previous, metric)}`} className="cursor-pointer outline-none focus:stroke-woori-blue" onPointerEnter={() => setSelectedHour(bucket.hour)} onFocus={() => setSelectedHour(bucket.hour)} onClick={() => setSelectedHour(bucket.hour)} onKeyDown={(event) => { if (event.key === 'Enter' || event.key === ' ') { event.preventDefault(); setSelectedHour(bucket.hour) } }} />
        {(bucket.hour % 2 === 0 || index === visible.length - 1) && <text x={x(bucket.hour)} y={BOTTOM + 22} textAnchor="middle" fill="#6b7380" fontSize="13" aria-hidden="true">{String(bucket.hour).padStart(2, '0')}시</text>}
      </g>)}
    </svg>
    <div className="mt-1 flex flex-wrap justify-center gap-x-5 gap-y-1 text-[11px] text-ink-sub sm:text-caption"><span className="flex items-center gap-1.5"><span aria-hidden="true" className="h-[3px] w-6 rounded-full bg-[#087cc1]" />{currentLabel}</span><span className="flex items-center gap-1.5"><span aria-hidden="true" className="h-[3px] w-6 rounded-full bg-[#a4a8ac]" />{previousLabel}</span></div>
  </div>
}
