import { formatSalesDate, lineSalesPath } from '@/features/sales/analytics'
import { won } from '@/lib/format'

/**
 * 월말 예상 매출 그래프 — 실제 매출(실선) · 예상 매출(점선) · 예상 범위(옅은 띠)
 *   매출 현황 그래프와 같은 꺾은선 (곡선 없음). 화면 읽기 프로그램용 표를 함께 둔다
 * @param model forecastMonthEnd() 결과
 */
export default function SalesForecastChart({ model }) {
  const { actual, forecast } = model
  const rows = [...actual.map((d) => ({ ...d, kind: 'actual' })), ...forecast.map((d) => ({ ...d, kind: 'forecast' }))]
  const ceiling = Math.max(100000, Math.ceil(Math.max(...rows.map((d) => d.upper ?? d.amount)) / 100000) * 100000)
  const x = (i) => (rows.length === 1 ? 400 : 16 + (i / (rows.length - 1)) * 768)
  const y = (v) => 224 - (v / ceiling) * 200
  const points = rows.map((d, i) => ({ ...d, x: x(i), y: y(d.amount) }))
  const lastActual = points[actual.length - 1]
  const actualPath = lineSalesPath(points.slice(0, actual.length))
  const forecastPath = lineSalesPath([lastActual, ...points.slice(actual.length)])
  const band = forecast.length
    ? `M ${lastActual.x} ${lastActual.y} ${forecast.map((d, i) => `L ${x(actual.length + i)} ${y(d.upper)}`).join(' ')} ${forecast
        .map((d, i) => `L ${x(actual.length + forecast.length - 1 - i)} ${y(forecast[forecast.length - 1 - i].lower)}`)
        .join(' ')} Z`
    : ''
  const labels = [0, actual.length - 1, rows.length - 1]

  return (
    <figure className="m-0 flex flex-col gap-3">
      <div className="flex flex-wrap items-center gap-x-4 gap-y-1 text-caption text-ink-sub" aria-hidden="true">
        <span className="flex items-center gap-1.5"><span className="h-0.5 w-5 bg-woori-blue" />실제 매출</span>
        <span className="flex items-center gap-1.5"><span className="h-0 w-5 border-t-2 border-dashed border-woori-deep" />예상 매출</span>
        <span className="flex items-center gap-1.5"><span className="h-3 w-5 rounded-sm bg-woori-blue/15" />예상 범위</span>
      </div>
      <div className="relative pl-10 sm:pl-12">
        <div aria-hidden="true" className="absolute top-0 left-0 h-60 text-[10px] text-ink-sub sm:text-caption">
          {[1, 0.75, 0.5, 0.25, 0].map((ratio, index) => (
            <span key={ratio} className="absolute -translate-y-1/2 whitespace-nowrap" style={{ top: `${24 + index * 50}px` }}>
              {won((ceiling * ratio) / 10000)}만
            </span>
          ))}
        </div>
        <svg aria-hidden="true" viewBox="0 0 800 240" preserveAspectRatio="none" className="h-60 w-full overflow-visible">
          {[24, 74, 124, 174, 224].map((v) => <line key={v} x1="0" x2="800" y1={v} y2={v} stroke="var(--color-line)" strokeDasharray="4 5" />)}
          {band && <path d={band} fill="var(--color-woori-blue)" fillOpacity="0.12" />}
          <line x1={lastActual.x} x2={lastActual.x} y1="14" y2="224" stroke="var(--color-ink-mute, #9ca3af)" strokeDasharray="3 4" />
          <path d={actualPath} fill="none" stroke="var(--color-woori-blue)" strokeWidth="3" strokeLinejoin="miter" vectorEffect="non-scaling-stroke" />
          {forecast.length > 0 && <path d={forecastPath} fill="none" stroke="var(--color-woori-deep)" strokeWidth="2.5" strokeDasharray="6 5" strokeLinejoin="miter" vectorEffect="non-scaling-stroke" />}
        </svg>
        <div aria-hidden="true" className="relative h-4 text-[11px] text-ink-sub">
          {labels.map((i, n) => (
            <span key={n} className="absolute -translate-x-1/2 whitespace-nowrap" style={{ left: `${(points[i].x / 800) * 100}%` }}>
              {formatSalesDate(rows[i].date)}{n === 1 ? ' (기준)' : ''}
            </span>
          ))}
        </div>
      </div>
      <table className="sr-only">
        <caption>날짜별 실제 · 예상 매출</caption>
        <thead><tr><th>날짜</th><th>구분</th><th>매출</th><th>예상 범위</th></tr></thead>
        <tbody>{rows.map((d) => <tr key={d.date}><td>{d.date}</td><td>{d.kind === 'actual' ? '실제' : '예상'}</td><td>{won(d.amount)}원</td><td>{d.kind === 'forecast' ? `${won(d.lower)}~${won(d.upper)}원` : ''}</td></tr>)}</tbody>
      </table>
    </figure>
  )
}
