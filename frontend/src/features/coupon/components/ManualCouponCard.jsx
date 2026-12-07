import { TicketPlus } from 'lucide-react'
import { Button } from '@/components/common/ui'

export default function ManualCouponCard() {
  return <section className="flex w-full min-w-0 flex-col gap-3 rounded-card border border-line bg-white p-5">
    <div className="flex items-start gap-1.5 sm:items-center sm:gap-2"><TicketPlus size={18} className="shrink-0 text-ink-sub" aria-hidden="true" /><h3 className="text-h2 leading-snug font-bold text-ink">사장님 직접 등록 쿠폰</h3></div>
    <Button to="/benefits/create" full={false} variant="outline" className="mt-auto max-w-full self-start h-9! px-3! text-caption">쿠폰 직접 등록</Button>
  </section>
}
