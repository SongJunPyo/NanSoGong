import { Link } from 'react-router-dom'
import { Ticket } from 'lucide-react'

/** 목록과 추천이 함께 사용하는 작은 쿠폰 카드. 전체를 눌러 상세/생성으로 이동한다. */
export default function CouponTicketCard({ to, onClick, title, discount, dates, status, reason, preview, selected }) {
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
  const className = `relative flex min-w-0 flex-col gap-2 rounded-2xl border border-woori-blue/15 bg-woori-tint p-3 text-left transition-colors hover:bg-woori-blue/10 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue sm:p-4 before:absolute before:top-1/2 before:-left-px before:h-5 before:w-2 before:-translate-y-1/2 before:rounded-r-full before:bg-white after:absolute after:top-1/2 after:-right-px after:h-5 after:w-2 after:-translate-y-1/2 after:rounded-l-full after:bg-white ${selected ? 'ring-2 ring-woori-blue' : ''}`
  return to ? <Link to={to} className={className}>{content}</Link> : <button type="button" onClick={onClick} className={`${className} cursor-pointer`}>{content}</button>
}
