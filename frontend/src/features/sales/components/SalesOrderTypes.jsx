import { CircleHelp } from 'lucide-react'
import { formatSalesCount } from '../salesModel'

const TYPES = { DINE_IN: { label: '매장', color: '#cbd0d7' }, TAKEOUT: { label: '포장', color: '#2879f5' }, DELIVERY: { label: '배달', color: '#20b58b' }, UNKNOWN: { label: '미확인', color: '#a68ce3' } }

export default function SalesOrderTypes({ data, loading, compact = false }) {
  const types = data?.overview?.orderTypes
  const visible = (types ?? []).filter((type) => type.orderCount > 0)
  const end = Math.min(100, visible.reduce((sum, type) => sum + Number(type.share), 0))
  const segments = visible.map((type, index) => {
    const start = Math.min(100, visible.slice(0, index).reduce((sum, entry) => sum + Number(entry.share), 0))
    return `${TYPES[type.type]?.color ?? '#a68ce3'} ${start}% ${Math.min(100, start + Number(type.share))}%`
  })
  return <section aria-label="판매 유형" className={`flex min-w-0 flex-col ${compact ? 'gap-2' : 'gap-3 rounded-card bg-surface-muted p-5'}`}>
    <div className="flex items-center justify-between gap-2"><h3 className={compact ? 'text-[12px] font-normal text-ink-sub sm:text-caption' : 'text-label font-bold text-ink'}>판매 유형</h3>{compact && <span role="img" aria-label="저장된 주문의 매장·포장·배달 유형별 건수와 비율이에요." title="저장된 주문의 매장·포장·배달 유형별 건수와 비율이에요." className="shrink-0 text-ink-mute"><CircleHelp size={13} aria-hidden="true" /></span>}</div>
    {loading ? compact ? <div className="flex flex-col gap-2"><p role="status" aria-label="판매 유형 조회 중" className="num text-[clamp(17px,4.5vw,24px)] font-bold leading-tight text-ink lg:text-[26px]">…</p><p className="text-[11px] leading-relaxed text-ink-sub sm:text-caption">판매 유형 조회 중…</p></div> : <p role="status" className="text-caption text-ink-sub">조회 중…</p>
      : !types?.length ? <p className="text-caption text-ink-sub">판매 유형을 확인할 수 없어요.</p>
        : <div className={compact ? 'grid grid-cols-[minmax(0,1fr)_48px] items-center gap-2 sm:grid-cols-[minmax(0,1fr)_64px]' : 'flex flex-wrap items-center justify-between gap-4'}>
          <ul className={`flex min-w-0 flex-col gap-2 ${compact ? 'text-[11px] sm:text-caption' : 'text-caption'}`}>{types.filter((type) => type.orderCount > 0 || ['DINE_IN', 'TAKEOUT'].includes(type.type)).map((type) => <li key={type.type} className={`flex items-center ${compact ? 'gap-1.5' : 'gap-2'}`}><span className={`${compact ? 'size-2.5' : 'size-3'} shrink-0 rounded`} style={{ backgroundColor: TYPES[type.type]?.color ?? '#a68ce3' }} /><span>{TYPES[type.type]?.label ?? '미확인'} <span className="num font-bold">{type.share}% · {formatSalesCount(type.orderCount)}</span></span></li>)}</ul>
          <div role="img" aria-label={segments.length ? types.filter((type) => type.orderCount > 0).map((type) => `${TYPES[type.type]?.label ?? '미확인'} ${type.share}%`).join(', ') : '주문 없음'} className={`grid shrink-0 place-items-center rounded-full ${compact ? 'size-12 self-center sm:size-16' : 'size-24 sm:size-28'}`} style={{ background: segments.length ? `conic-gradient(${segments.join(', ')}, #e5e7eb ${end}% 100%)` : '#e5e7eb' }}><div className={`rounded-full bg-surface-muted ${compact ? 'size-8 sm:size-11' : 'size-16 sm:size-[76px]'}`} /></div>
        </div>}
    {data?.overview && data.overview.receivedDays < Math.round((Date.parse(data.to) - Date.parse(data.from)) / 86400000) + 1 && <p className="text-caption text-ink-sub">받은 주문 내역 기준이에요.</p>}
  </section>
}
