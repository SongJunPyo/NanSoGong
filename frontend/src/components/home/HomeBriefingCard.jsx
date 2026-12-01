import { useId, useState } from 'react'
import { Link } from 'react-router-dom'
import { ChevronDown } from 'lucide-react'
import { homeInventoryCard } from '@/features/home/homeModel'

const SEVERITY = {
  urgent: { mark: '●', badge: 'bg-danger-bg text-danger', bar: 'bg-danger' },
  warning: { mark: '◐', badge: 'bg-warning-bg text-amber-800', bar: 'bg-amber-500' },
  normal: { mark: '○', badge: 'bg-surface-muted text-[#4B5563]', bar: 'bg-[#9CA3AF]' },
}

/** 기존 현황 카드의 색상 막대·배지·숫자 한 줄·상세 접기·행동 버튼을 유지한다. */
export default function HomeBriefingCard({ item, historical }) {
  const [open, setOpen] = useState(false)
  const detailId = useId()
  const card = homeInventoryCard(item, { historical })
  const style = SEVERITY[card.severity]
  const urgent = card.severity === 'urgent'
  return <article className="relative flex min-w-0 flex-col gap-3 overflow-hidden rounded-card border border-line bg-white py-4 pr-4 pl-5 lg:gap-2.5 lg:py-3">
    <span aria-hidden="true" className={`absolute inset-y-0 left-0 w-1 ${style.bar}`} />
    <div className="flex flex-col gap-1">
      <div className="flex items-center gap-2">
        <span className={`inline-flex w-fit items-center gap-1 rounded-md px-2 py-1 text-[13px] leading-none font-bold ${style.badge}`}><span aria-hidden="true">{style.mark}</span>{card.tag}</span>
        <button type="button" aria-expanded={open} aria-controls={detailId} onClick={() => setOpen(!open)} className="relative z-10 -my-3 -mr-2 ml-auto inline-flex min-h-11 shrink-0 items-center gap-1 rounded-lg px-2 text-[13px] font-medium text-[#4B5563] hover:bg-surface-muted focus-visible:outline-2 focus-visible:outline-woori-blue">
          {open ? '접기' : '현황 자세히'}<ChevronDown size={16} aria-hidden="true" className={`transition-transform ${open ? 'rotate-180' : ''}`} />
        </button>
      </div>
      <h3 className="mt-1 text-[16px] leading-snug font-bold text-ink"><Link to="/inventory" className="after:absolute after:inset-0 hover:text-woori-blue focus-visible:outline-2 focus-visible:outline-woori-blue">{card.title}</Link></h3>
      <p className="num text-[13px] text-[#4B5563]">{card.headline}</p>
    </div>
    {urgent && <Link to="/inventory" className="relative z-10 inline-flex min-h-12 w-full items-center justify-center rounded-input bg-woori-deep px-4 text-label font-bold text-white hover:bg-woori-blue">재고 확인하기</Link>}
    {open && <div id={detailId} className="relative z-10 flex flex-col gap-3 bg-white">
      <p className="text-[13px] leading-relaxed text-[#4B5563]">{card.description}</p>
      <dl aria-label="이 항목의 현황 수치" className="flex flex-col gap-1.5 rounded-input bg-surface-muted px-3 py-2.5">
        {card.facts.map((fact) => <div key={fact.label} className="flex items-baseline justify-between gap-3 text-[13px]"><dt className="text-[#4B5563]">{fact.label}</dt><dd className={`num text-right font-bold ${fact.warn ? 'text-danger' : 'text-ink'}`}>{fact.value}</dd></div>)}
      </dl>
      {!urgent && <Link to="/inventory" className="inline-flex min-h-12 w-full items-center justify-center rounded-input border border-woori-deep px-4 text-label font-bold text-woori-deep hover:bg-woori-tint">재고 화면 보기</Link>}
    </div>}
  </article>
}
