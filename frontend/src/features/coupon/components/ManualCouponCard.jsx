import { TicketPlus } from 'lucide-react'
import { Button } from '@/components/common/ui'

export default function ManualCouponCard() {
  return <section className="flex h-full min-w-0 flex-col gap-3 rounded-card bg-surface-muted p-5 sm:p-6">
    <div className="flex items-center gap-2"><TicketPlus size={18} className="shrink-0 text-woori-blue" aria-hidden="true" /><h3 className="text-h2 font-bold text-ink">사장님 직접 등록 쿠폰</h3></div>
    <p className="text-caption leading-relaxed text-ink-sub">원하는 내용과 할인 조건을 직접 정하고 미리보기를 확인해 보세요.</p>
    <Button to="/benefits/create" full={false} className="mt-auto self-start">쿠폰 직접 등록</Button>
  </section>
}
