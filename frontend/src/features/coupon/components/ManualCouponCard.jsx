import { TicketPlus } from 'lucide-react'
import { Button } from '@/components/common/ui'

export default function ManualCouponCard() {
  return <section className="flex w-full min-w-0 flex-col gap-3 rounded-card bg-surface-muted p-4">
    <div className="flex items-center gap-1.5"><TicketPlus size={26} className="shrink-0 text-woori-blue" aria-hidden="true" /><h3 className="min-w-0 flex-1 text-[14px] leading-snug font-bold text-ink">사장님 직접 등록 쿠폰</h3><Button to="/benefits/create" full={false} variant="outline" className="h-8! shrink-0 px-2! text-[11px]!">직접 등록</Button></div>
    <p className="text-[12px] text-ink-sub">원하는 조건으로 직접 쿠폰 만들기</p>
  </section>
}
