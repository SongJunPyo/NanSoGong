import { ArrowRight, TicketPlus } from 'lucide-react'
import { Link } from 'react-router-dom'

export default function ManualCouponCard() {
  return <section className="flex min-w-0 flex-col gap-3 rounded-card bg-surface-muted p-5 sm:p-6">
    <TicketPlus size={24} className="text-woori-blue" aria-hidden="true" />
    <h3 className="text-h2 font-bold text-ink">사장님 직접 등록 쿠폰</h3>
    <p className="text-caption leading-relaxed text-ink-sub">원하는 내용과 할인 조건을 직접 정하고<br className="hidden sm:block" /> 미리보기를 확인해 보세요.</p>
    <Link to="/benefits/create" className="mt-auto inline-flex min-h-11 items-center gap-1 self-start rounded-lg text-caption font-bold text-woori-deep hover:underline focus-visible:outline-2 focus-visible:outline-woori-blue">쿠폰 직접 등록<ArrowRight size={16} aria-hidden="true" /></Link>
  </section>
}
