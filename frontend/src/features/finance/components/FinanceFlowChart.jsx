import { useId, useState } from 'react'
import { formatCalendarDate } from '@/utils/format'
import { financePointIndex, formatFinanceAmount } from '../financeModel'

/** 예시 잔액을 직선으로 연결한다. 표로도 같은 값을 확인할 수 있다. */
export default function FinanceFlowChart({ projection, operatingMinimum }) {
  const [active, setActive] = useState(null)
  const tooltipId = `finance-tooltip-${useId().replaceAll(':', '')}`
  const { points, lowest } = projection
  const floor = Math.min(0, lowest.balance)
  const ceiling = Math.max(operatingMinimum, ...points.map((point) => point.balance), 1) * 1.2
  const y = (amount) => 180 - (amount - floor) / (ceiling - floor) * 156
  const plotted = points.map((point, index) => ({ ...point, x: 26 + index / (points.length - 1) * 308, y: y(point.balance) }))
  const path = plotted.map((point, index) => `${index ? 'L' : 'M'} ${point.x} ${point.y}`).join(' ')
  const labelIndices = [...new Set([0, points.findIndex((point) => point === lowest), points.length - 1])]
  const dateIndices = [0, Math.floor((points.length - 1) / 2), points.length - 1]
  const dateLabel = (date) => date.slice(5).split('-').map(Number).join('/')
  const last = plotted.length - 1
  const selected = active == null ? null : plotted[Math.min(active, last)]
  const pick = (event) => {
    const rect = event.currentTarget.getBoundingClientRect()
    const position = ((event.clientX - rect.left) / rect.width * 360 - 26) / 308
    setActive(financePointIndex(position, plotted.length))
  }

  return <>
    <p className="mb-1 flex items-center justify-end gap-1.5 text-caption text-warning"><span aria-hidden="true" className="w-5 border-t border-dashed border-warning" />운영 기준 {formatFinanceAmount(operatingMinimum)}</p>
    <div role="group" tabIndex={0} aria-label="예시 자금 흐름 그래프. 마우스를 올리거나 터치해서 확인하세요. 좌우 방향키로 날짜를 옮길 수 있어요." aria-describedby={selected ? tooltipId : undefined}
      onPointerMove={pick}
      onPointerDown={(event) => { event.currentTarget.focus({ preventScroll: true }); pick(event) }}
      onPointerLeave={(event) => { if (event.pointerType === 'mouse') setActive(null) }}
      onFocus={() => setActive(last)} onBlur={() => setActive(null)}
      onKeyDown={(event) => {
        if (event.key === 'Escape') { setActive(null); return }
        if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return
        event.preventDefault()
        setActive((current) => event.key === 'Home' ? 0 : event.key === 'End' ? last : Math.max(0, Math.min(last, (current ?? last) + (event.key === 'ArrowRight' ? 1 : -1))))
      }}
      className="relative touch-pan-y rounded-input outline-none focus-visible:ring-2 focus-visible:ring-woori-blue">
      <svg aria-hidden="true" viewBox="0 0 360 218" className="w-full">
      <line x1="4" x2="348" y1="180" y2="180" stroke="var(--color-line)" />
      <path d={`${path} L 334 180 L 26 180 Z`} fill="var(--color-woori-blue)" fillOpacity="0.07" />
      <line x1="4" x2="348" y1={y(operatingMinimum)} y2={y(operatingMinimum)} stroke="var(--color-warning)" strokeDasharray="5 5" />
      <path d={path} fill="none" stroke="var(--color-woori-blue)" strokeWidth="2.5" strokeLinejoin="round" vectorEffect="non-scaling-stroke" />
      {labelIndices.map((index) => {
        const point = plotted[index]
        const short = point.balance < operatingMinimum
        return <g key={point.date}>
          <circle cx={point.x} cy={point.y} r="4.5" fill={short ? 'var(--color-warning)' : 'white'} stroke={short ? 'var(--color-warning)' : 'var(--color-woori-blue)'} strokeWidth="2" />
        </g>
      })}
      {selected && <>
        <line x1={selected.x} x2={selected.x} y1="24" y2="180" stroke="var(--color-ink-sub)" strokeDasharray="3 4" />
        <circle cx={selected.x} cy={selected.y} r="5" fill="white" stroke="var(--color-woori-blue)" strokeWidth="2" />
      </>}
      </svg>
      <div aria-hidden="true" className="pointer-events-none absolute inset-0">
        {!selected && labelIndices.map((index) => <span key={index} className="num absolute whitespace-nowrap text-caption font-bold text-ink" style={{ left: `${plotted[index].x / 360 * 100}%`, top: `${plotted[index].y / 218 * 100}%`, transform: `translate(${index === 0 ? '0' : index === points.length - 1 ? '-100%' : '-50%'}, calc(-100% - 10px))` }}>{formatFinanceAmount(plotted[index].balance)}</span>)}
        {dateIndices.map((index) => <span key={index} className="absolute bottom-0 -translate-x-1/2 text-caption text-ink-sub" style={{ left: `${plotted[index].x / 360 * 100}%` }}>{dateLabel(plotted[index].date)}</span>)}
      </div>
      {selected && <div id={tooltipId} role="tooltip" className="pointer-events-none absolute top-1 z-10 w-48 -translate-x-1/2 rounded-input bg-ink px-3 py-2.5 text-caption text-white shadow-lg" style={{ left: `clamp(96px, ${selected.x / 360 * 100}%, calc(100% - 96px))` }}>
        <p className="mb-2 font-bold">{selected.date.replaceAll('-', '.')} · 예시</p>
        <p className="flex justify-between gap-2">{active === 0 ? '현재 잔액' : '예상 잔액'}<span className="num font-bold">{formatFinanceAmount(selected.balance)}</span></p>
        {active === 0 ? <p className="mt-1 text-white/70">예측 시작 시점의 잔액이에요.</p> : <>
          <p className="mt-1 flex justify-between gap-2">정산 예정<span className="num">{formatFinanceAmount(selected.settlement, true)}</span></p>
          <p className="mt-1 flex justify-between gap-2">지출 예정<span className="num">{formatFinanceAmount(-selected.expense)}</span></p>
        </>}
      </div>}
    </div>
    <table className="sr-only"><caption>일자별 자금 예시</caption><thead><tr><th>날짜</th><th>잔액</th></tr></thead><tbody>{points.map((point) => <tr key={point.date}><td>{formatCalendarDate(point.date)}</td><td>{formatFinanceAmount(point.balance)}</td></tr>)}</tbody></table>
  </>
}
