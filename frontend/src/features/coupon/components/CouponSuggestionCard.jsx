import { Link } from 'react-router-dom'
import { CalendarDays, ChevronRight, FileText } from 'lucide-react'

const STATUS_STYLE = {
  amber: 'bg-warning-bg text-warning',
  warn: 'bg-danger-bg text-danger',
  gray: 'bg-surface-muted text-ink-sub',
  ok: 'bg-success-bg text-success',
}

/** 검토 전 추천은 흰 제안서 카드로, 실제 쿠폰은 기존 티켓 카드로 구분한다. */
export default function CouponSuggestionCard({ to, title, discount, status, statusTone = 'gray', dates, reason }) {
  return <Link to={to} className="group relative flex min-h-56 min-w-0 flex-col gap-3 overflow-hidden rounded-card border border-line bg-white p-3 pl-4 shadow-sm transition hover:border-woori-blue/50 hover:shadow-md focus-visible:outline-2 focus-visible:outline-woori-blue sm:p-4 sm:pl-5 before:absolute before:inset-y-0 before:left-0 before:w-1 before:bg-woori-deep">
    <div className="flex flex-wrap items-center justify-between gap-1.5">
      <span className="inline-flex items-center gap-1 text-[10px] font-bold text-woori-deep sm:text-[11px]"><FileText size={13} aria-hidden="true" />AI 추천</span>
      <span className={`rounded-full px-2 py-1 text-[10px] font-bold sm:text-[11px] ${STATUS_STYLE[statusTone] ?? STATUS_STYLE.gray}`}>{status}</span>
    </div>
    <h3 className="line-clamp-2 text-[13px] leading-relaxed font-bold text-ink sm:text-label">{title}</h3>
    <p className="num break-words text-[18px] leading-tight font-bold text-woori-deep sm:text-[21px]">{discount}</p>
    {reason && <div className="rounded-lg bg-surface-muted p-2.5"><p className="line-clamp-3 text-[10px] leading-relaxed break-words text-ink-sub sm:text-[11px]">{reason}</p></div>}
    <div className="mt-auto flex min-w-0 items-center gap-1.5 border-t border-line pt-2 text-[10px] text-ink-sub sm:text-[11px]">
      {dates && <><CalendarDays size={12} aria-hidden="true" className="shrink-0" /><span className="min-w-0 break-words">{dates}</span></>}
      <ChevronRight size={16} aria-hidden="true" className="ml-auto shrink-0 text-woori-deep transition-transform group-hover:translate-x-0.5" />
    </div>
  </Link>
}
