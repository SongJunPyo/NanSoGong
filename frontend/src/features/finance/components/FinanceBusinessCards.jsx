import { ExternalLink } from 'lucide-react'
import { Card, P, Pill } from '@/components/common/ui'
import { won } from '@/lib/format'
import { todayDateKey } from '@/utils/format'
import { BUSINESS_CARDS, businessCardNeedsReview } from '../businessCards'

const linkClass = 'inline-flex min-h-[52px] w-full items-center justify-center gap-2 rounded-button bg-woori-deep px-4 py-3 text-label font-bold text-white focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-woori-blue'

export default function FinanceBusinessCards({ today = todayDateKey() }) {
  return <div className="flex min-w-0 flex-col gap-4 pb-3">
    <div><Pill>공식 상품 안내</Pill></div>
    <P>매장 지출에 필요한 혜택과 이용 조건을 비교해 보세요. 신청은 발급사 공식 사이트나 앱에서 진행해요.</P>
    {BUSINESS_CARDS.map((card) => <Card key={card.id} tone="line" pad="p-4" gap="gap-3">
      <div>
        <p className="text-caption text-ink-sub">{card.issuer} · {card.type}</p>
        <h3 className="mt-1 break-words text-h2 font-bold text-ink">{card.name}</h3>
      </div>
      <ul className="list-disc space-y-1 pl-4 text-label text-ink">{card.benefits.map((benefit) => <li key={benefit}>{benefit}</li>)}</ul>
      <dl className="flex flex-col gap-3 rounded-input bg-surface-muted p-3 text-caption">
        <div><dt className="font-bold text-ink">연회비</dt><dd className="mt-1 text-ink-sub">{card.annualFees.map((fee) => `${fee.label} ${fee.amount === 0 ? '없음' : `${won(fee.amount)}원`}`).join(' · ')}</dd></div>
        <div><dt className="font-bold text-ink">전월 실적과 한도</dt><dd className="mt-1 text-ink-sub">{card.spending}<br />{card.limit}</dd></div>
        <div><dt className="font-bold text-ink">주요 제외 조건</dt><dd className="mt-1"><ul className="space-y-2">{card.exclusions.map((item) => <li key={item.label}><strong className="font-medium text-ink">{item.label}</strong><p className="mt-0.5 text-ink-sub">{item.detail}</p></li>)}</ul></dd></div>
      </dl>
      <P small>{card.application}</P>
      <p className="text-caption text-ink-sub">상품 정보 확인일 <time dateTime={card.checkedOn}>{card.checkedOn}</time> · 발급사 공식 상품 안내 기준</p>
      {businessCardNeedsReview(card.checkedOn, today) && <p role="status" className="rounded-input bg-warning-bg p-3 text-caption text-ink">상품 정보 재확인이 필요해요. 아래 공식 페이지에서 최신 혜택·연회비·발급 조건을 확인해 주세요.</p>}
      <a href={card.sourceUrl} target="_blank" rel="noopener noreferrer" referrerPolicy="no-referrer" className={linkClass}>
        {card.linkLabel}<ExternalLink size={16} aria-hidden="true" className="shrink-0" /><span className="sr-only"> ({card.name}, {card.issuer} 공식 사이트, 새 창)</span>
      </a>
      <p className="text-center text-caption text-ink-sub">{card.issuer} 공식 사이트 · 새 창</p>
    </Card>)}
    <P small>개인별 추천이나 발급 가능 여부를 판단한 결과는 아니에요. 혜택·연회비·실적 조건은 바뀔 수 있으니 신청 전에 공식 상품설명서와 약관을 확인해 주세요.</P>
  </div>
}
