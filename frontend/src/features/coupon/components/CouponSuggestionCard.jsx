import { Link } from 'react-router-dom'
import { ChevronRight, FileText } from 'lucide-react'

const STATUS_STYLE = {
  amber: 'bg-warning-bg text-warning',
  warn: 'bg-danger-bg text-danger',
  gray: 'bg-surface-muted text-ink-sub',
  ok: 'bg-success-bg text-success',
}

/** 검토 전 추천은 흰 제안서 카드로, 실제 쿠폰은 기존 티켓 카드로 구분한다. */
export default function CouponSuggestionCard({ to, title, discount, status, statusTone = 'gray' }) {
  return <Link to={to} className="group relative flex min-h-32 min-w-0 flex-col gap-3 overflow-hidden rounded-card border border-line bg-white p-4 transition-colors hover:bg-surface-muted focus-visible:outline-2 focus-visible:outline-woori-blue">
    <div className="flex flex-wrap items-center justify-between gap-1.5">
      <span className="inline-flex items-center gap-1 text-caption font-bold text-woori-deep sm:text-[11px]"><FileText size={13} aria-hidden="true" />AI 추천</span>
      <span className={`rounded-full px-2 py-1 text-caption font-bold sm:text-[11px] ${STATUS_STYLE[statusTone] ?? STATUS_STYLE.gray}`}>{status}</span>
    </div>
    <h3 className="line-clamp-2 text-label leading-relaxed font-bold text-ink sm:text-label">{title}</h3>
    <p className="num break-words text-[18px] leading-tight font-bold text-ink sm:text-[21px]">{discount}</p>
    <div className="mt-auto flex min-w-0 items-center gap-1.5 border-t border-line pt-2 text-caption text-ink-sub sm:text-[11px]">
      <span className="font-bold text-woori-deep">쿠폰 검토</span>
      <ChevronRight size={16} aria-hidden="true" className="ml-auto shrink-0 text-woori-deep transition-transform group-hover:translate-x-0.5" />
    </div>
  </Link>
}
