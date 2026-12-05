import { Link } from 'react-router-dom'
import { Ticket } from 'lucide-react'

/** 목록에서는 상세를 열고, 상세 상단에서는 읽기 전용 쿠폰 정보로 표시한다. */
export default function CouponTicketCard({ to, onClick, title, discount, dates, status, reason, preview, selected, readOnly = false }) {
  const content = <>
    <div className="flex flex-wrap items-center justify-between gap-1.5"><Ticket size={25} className="shrink-0 text-woori-deep" aria-hidden="true" /><span className="rounded-chip bg-white/80 px-2 py-1 text-[10px] font-semibold text-woori-deep">{status}</span></div>
    <h3 className="line-clamp-2 break-words text-[13px] font-bold leading-snug text-ink sm:text-label">{title}</h3>
    <p className="break-words text-label font-bold leading-snug text-woori-deep sm:text-h2">{discount}</p>
    <div className="mt-1 border-t border-dashed border-woori-blue/25 pt-2">
      {reason && <p className="line-clamp-3 break-words text-[11px] leading-relaxed text-ink-sub">{reason}</p>}
      {dates && <p className="mt-1 break-words text-[10px] leading-relaxed text-ink-sub">{dates}</p>}
      {preview && <span className="mt-1 block text-[10px] font-bold text-warning">화면 시연</span>}
    </div>
  </>
  const className = `relative flex min-w-0 flex-col gap-2 rounded-2xl border border-line bg-woori-tint p-3 text-left sm:p-4 before:absolute before:top-1/2 before:-left-px before:h-5 before:w-2 before:-translate-y-1/2 before:rounded-r-full before:bg-white after:absolute after:top-1/2 after:-right-px after:h-5 after:w-2 after:-translate-y-1/2 after:rounded-l-full after:bg-white ${readOnly ? '' : 'transition duration-150 hover:bg-woori-blue/10 hover:shadow-md focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue active:scale-[0.99]'}`
  if (readOnly) return <div className={className}>{content}</div>
  return to ? <Link to={to} className={className}>{content}</Link> : <button type="button" onClick={onClick} aria-pressed={selected} className={`${className} cursor-pointer`}>{content}</button>
}

/** 받은 쿠폰 수에 맞춰 마지막 줄만 채운다. 추가 예정 카드는 조작·성과·승인 건수에 포함하지 않는다. */
export function CouponTicketPlaceholders({ count }) {
  if (!count) return null
  const spaces = (columns) => (columns - count % columns) % columns
  return Array.from({ length: 3 }, (_, index) => <div key={index} aria-hidden="true" className={`${index < spaces(2) ? 'flex' : 'hidden'} ${index < spaces(3) ? 'sm:flex' : 'sm:hidden'} ${index < spaces(4) ? 'lg:flex' : 'lg:hidden'} relative min-h-40 min-w-0 items-center justify-center rounded-2xl border border-dashed border-ink-mute/40 bg-surface-muted p-3 text-center sm:p-4 before:absolute before:top-1/2 before:-left-px before:h-5 before:w-2 before:-translate-y-1/2 before:rounded-r-full before:bg-white after:absolute after:top-1/2 after:-right-px after:h-5 after:w-2 after:-translate-y-1/2 after:rounded-l-full after:bg-white`}><span className="text-caption font-bold text-ink-sub sm:text-label">추가 예정</span></div>)
}
