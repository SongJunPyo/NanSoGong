import { ExternalLink } from 'lucide-react'
import { formatCalendarDate, formatCashflowAmount } from '@/utils/format'
import { FUNDING_LINKS } from '../fundsPlanModel'

export function FinanceFundingLinks() {
  return <section className="flex flex-col gap-3 pb-5">
      {FUNDING_LINKS.map((link) => <a key={link.url} href={link.url} target="_blank" rel="noopener noreferrer" referrerPolicy="no-referrer" className="flex items-center justify-between gap-3 rounded-card bg-surface-muted p-4 transition hover:bg-woori-tint focus-visible:outline-2 focus-visible:outline-woori-blue"><span><strong className="text-label text-ink">{link.label}</strong><span className="mt-1 block text-caption text-ink-sub">{link.description}</span></span><ExternalLink size={17} className="shrink-0 text-woori-deep" /><span className="sr-only">새 창</span></a>)}
    </section>
}

export function FundsPlanDetails({ data }) {
  if (!data) return null
  return <details className="text-caption text-ink-sub"><summary className="min-h-11 cursor-pointer content-center font-bold text-woori-deep">날짜별 내역·계산 기준</summary><ul className="mb-3 list-disc space-y-2 pl-4">{data.notices.map((notice) => <li key={notice}>{notice}</li>)}</ul><ul className="flex flex-col gap-2">{data.calendar.map((day) => <li key={day.date} className="flex flex-wrap justify-between gap-2 border-t border-line py-2"><span>{formatCalendarDate(day.date)}</span><span>입금 {formatCashflowAmount(day.settlement)} · 예상 입금 {formatCashflowAmount(day.estimatedReceipt)} · 지출 {formatCashflowAmount(day.expense)}</span><strong className="w-full text-right text-ink">잔액 {formatCashflowAmount(day.balance)}</strong></li>)}</ul></details>
}
