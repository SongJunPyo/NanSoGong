import { TicketPlus } from 'lucide-react'
import { Button } from '@/components/common/ui'

export default function ManualCouponCard() {
  return <section className="flex w-full min-w-0 flex-col gap-3 rounded-card border border-line/60 bg-surface-muted p-3 sm:p-6">
    <div className="flex items-start gap-1.5 sm:items-center sm:gap-2"><TicketPlus size={18} className="shrink-0 text-ink-sub" aria-hidden="true" /><h3 className="text-[16px] leading-snug font-bold text-ink-sub sm:text-[18px]">사장님 직접 등록 쿠폰</h3></div>
    <p className="text-[11px] leading-relaxed text-ink-sub sm:text-caption">원하는 내용과 할인 조건을 직접 정하고 미리보기를 확인해 보세요.</p>
    <Button to="/benefits/create" full={false} variant="outline" className="mt-auto max-w-full self-start text-ink-sub! max-sm:h-10! max-sm:px-2! max-sm:text-[12px]!">쿠폰 직접 등록</Button>
  </section>
}
