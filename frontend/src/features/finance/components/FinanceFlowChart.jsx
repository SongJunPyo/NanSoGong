import { formatCalendarDate } from '@/utils/format'
import { formatFinanceAmount } from '../financeModel'

/** 예시 잔액을 직선으로 연결한다. 표로도 같은 값을 확인할 수 있다. */
export default function FinanceFlowChart({ projection, operatingMinimum }) {
  const { points, lowest } = projection
  const floor = Math.min(0, lowest.balance)
  const ceiling = Math.max(operatingMinimum, ...points.map((point) => point.balance), 1) * 1.2
  const y = (amount) => 180 - (amount - floor) / (ceiling - floor) * 156
  const plotted = points.map((point, index) => ({ ...point, x: 26 + index / (points.length - 1) * 308, y: y(point.balance) }))
  const path = plotted.map((point, index) => `${index ? 'L' : 'M'} ${point.x} ${point.y}`).join(' ')
  const labelIndices = [...new Set([0, points.findIndex((point) => point === lowest), points.length - 1])]
  const dateIndices = [0, Math.floor((points.length - 1) / 2), points.length - 1]
  const dateLabel = (date) => date.slice(5).split('-').map(Number).join('/')

  return <>
    <p className="mb-1 flex items-center justify-end gap-1.5 text-caption text-warning"><span aria-hidden="true" className="w-5 border-t border-dashed border-warning" />운영 기준 {formatFinanceAmount(operatingMinimum)}</p>
    <div className="relative">
      <svg role="img" aria-label="예시 자금 흐름 그래프. 아래 일자별 자금 예시 표에서 금액을 확인할 수 있어요." viewBox="0 0 360 218" className="w-full">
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
      </svg>
      <div aria-hidden="true" className="pointer-events-none absolute inset-0">
        {labelIndices.map((index) => <span key={index} className="num absolute whitespace-nowrap text-caption font-bold text-ink" style={{ left: `${plotted[index].x / 360 * 100}%`, top: `${plotted[index].y / 218 * 100}%`, transform: `translate(${index === 0 ? '0' : index === points.length - 1 ? '-100%' : '-50%'}, calc(-100% - 10px))` }}>{formatFinanceAmount(plotted[index].balance)}</span>)}
        {dateIndices.map((index) => <span key={index} className="absolute bottom-0 -translate-x-1/2 text-caption text-ink-sub" style={{ left: `${plotted[index].x / 360 * 100}%` }}>{dateLabel(plotted[index].date)}</span>)}
      </div>
    </div>
    <table className="sr-only"><caption>일자별 자금 예시</caption><thead><tr><th>날짜</th><th>잔액</th></tr></thead><tbody>{points.map((point) => <tr key={point.date}><td>{formatCalendarDate(point.date)}</td><td>{formatFinanceAmount(point.balance)}</td></tr>)}</tbody></table>
  </>
}
