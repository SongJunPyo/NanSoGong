import { CalendarDays, Coffee, TrendingDown } from 'lucide-react'
import { H2 } from '@/components/common/ui'
import { benefitText, menuText, periodText, scheduleText } from '../promotionModel'

export default function CouponRecommendationReason({ suggestion, menuNames, reason = suggestion.payload?.reason || suggestion.summary || '' }) {
  const payload = suggestion.payload ?? {}
  const sentences = reason.split(/(?<=[.!?])\s+|\n+/u).map((text) => text.trim()).filter(Boolean).filter((text) => !/이 두 시간대에 할인을 적용해|할인액은.*할인 상한/.test(text))
  const observation = sentences.find((text) => hourOrders(text).length > 0)
  const hours = observation ? hourOrders(observation) : []
  const periodNotes = sentences.filter((text) => text !== observation && /겹치|중복|충돌|운영 시작|시작일|기간/.test(text))
  const proposalNotes = sentences.filter((text) => text !== observation && !periodNotes.includes(text)
    && /할인/.test(text) && /제안|추천|방문|유도|늘리/.test(text))
  const otherNotes = sentences.filter((text) => text !== observation && !periodNotes.includes(text) && !proposalNotes.includes(text))
  const groups = []
  for (let i = 0; i < hours.length; i += 4) groups.push(hours.slice(i, i + 4))
  const period = observationPeriod(reason)

  return <section className="flex min-w-0 flex-col gap-4 rounded-card bg-woori-tint p-4 sm:p-5">
    <H2>추천 이유</H2>
    {hours.length > 0 && <div className="space-y-2">
      <p className="flex flex-wrap items-center gap-x-2 gap-y-1 text-caption font-bold text-ink sm:text-label">
        <TrendingDown size={18} aria-hidden="true" className="shrink-0 text-woori-deep" />
        <span>주문이 적은 시간대{period && ` (${period})`}</span>
      </p>
      {groups.map((group, index) => <table key={index} aria-label="추천 근거 시간대별 주문 수" className="num w-full table-fixed text-center text-caption text-ink sm:text-label">
        <thead><tr>{group.map(({ hour }) => <th key={hour} scope="col" className="border-b border-line px-1 py-2 font-bold">{hour}시</th>)}</tr></thead>
        <tbody><tr>{group.map(({ hour, orders }) => <td key={hour} className="px-1 py-2">{orders}건</td>)}</tr></tbody>
      </table>)}
    </div>}
    {otherNotes.length > 0 && <div className="space-y-2 text-caption leading-relaxed break-words text-ink-sub">
      {otherNotes.map((text, index) => <p key={index}><strong className="text-ink">근거: </strong>{text}</p>)}
    </div>}
    <dl className="space-y-3 text-caption leading-relaxed text-ink-sub sm:text-label">
      <div className="flex items-start gap-2">
        <dt className="flex shrink-0 items-center gap-2 font-bold text-ink"><Coffee size={18} aria-hidden="true" className="text-woori-deep" />제안</dt>
        <dd className="min-w-0 break-words">{proposalNotes.length ? proposalNotes.join(' ') : <>{menuText(payload.menuIds, menuNames)} <strong className="text-ink">{benefitText(payload)}</strong>으로 방문 유도</>}</dd>
      </div>
      <div className="flex items-start gap-2">
        <dt className="flex shrink-0 items-center gap-2 font-bold text-ink"><CalendarDays size={18} aria-hidden="true" className="text-woori-deep" />기간</dt>
        <dd className="min-w-0 break-words">{periodNotes.length ? periodNotes.join(' ') : <><strong className="text-ink">{periodText(payload)}</strong> · {scheduleText(payload)}</>}</dd>
      </div>
    </dl>
  </section>
}

// 기존 API의 reason에 명시된 시간·건수만 표로 옮긴다. 판매 수치를 합산하거나 추정하지 않는다.
function hourOrders(text) {
  const rows = new Map()
  for (const match of text.matchAll(/(\d{1,2})\s*시\s*[(（:：]?\s*(\d[\d,]*)\s*건/g)) {
    const hour = Number(match[1])
    if (hour <= 23 && !rows.has(hour)) rows.set(hour, { hour, orders: match[2] })
  }
  return [...rows.values()]
}

function observationPeriod(reason) {
  const dates = reason.match(/(?:\d{4}-)?(\d{1,2})-(\d{1,2})\s*(?:부터|[~～–])\s*(?:\d{4}-)?(\d{1,2})-(\d{1,2})/)
    ?? reason.match(/(?:\d{4}년\s*)?(\d{1,2})월\s*(\d{1,2})일?\s*(?:부터|[~～–])\s*(?:\d{4}년\s*)?(\d{1,2})월\s*(\d{1,2})일?/)
  return dates ? `${Number(dates[1])}/${Number(dates[2])}~${Number(dates[3])}/${Number(dates[4])}` : null
}
