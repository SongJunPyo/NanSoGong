import { useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { ChevronRight, CreditCard, Link2 } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Button, Card, Divider, H2, ListRow, P, Pill } from '@/components/common/ui'
import { InlineError } from '@/components/ui/inline-error'
import { SegmentedControl } from '@/components/ui/segmented-control'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import { formatCalendarDate } from '@/utils/format'
import FinanceFlowChart from '../components/FinanceFlowChart'
import FinanceGuideSheet from '../components/FinanceGuideSheet'
import FinanceBankLink from '../components/FinanceBankLink'
import { FINANCE_PERIODS, financeProjection, formatFinanceAmount, formatFinanceDate } from '../financeModel'
import { useFinancePreview } from '../queries'

export default function FinancePage() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  return <Screen title={<span className="flex min-w-0 items-center gap-2 sm:gap-3"><span className="shrink-0">금융</span><span className="min-w-0 truncate border-l border-ink-mute/40 pl-2 text-caption font-normal text-ink-sub sm:pl-3 sm:text-label">우리 매장 자금 관리</span></span>} back={false} tab wide compact>
    <div className="flex flex-wrap items-center gap-2 text-caption text-ink-sub"><Pill>예시 화면</Pill><span>설명용 예시 금액이에요. 실제 계좌·예측 데이터가 아니에요.</span></div>
    {memberId && storeId ? <FinanceContent key={`${memberId}:${epoch}:${storeId}`} />
      : <Card tone="line"><P>금융 화면을 볼 매장을 먼저 선택해 주세요.</P><Link to="/" className="min-h-11 content-center font-bold text-woori-deep">홈에서 매장 선택</Link></Card>}
  </Screen>
}

function FinanceContent() {
  const [days, setDays] = useState(7)
  const [guide, setGuide] = useState(null)
  const guideTrigger = useRef(null)
  const query = useFinancePreview(days)
  if (query.isPending) return <p role="status" className="py-12 text-label text-ink-sub">금융 예시 화면을 불러오고 있어요.</p>
  if (query.isError) return <Card tone="line"><InlineError>{query.error.message}</InlineError><Button variant="outline" onClick={() => query.refetch()}>다시 보기</Button></Card>
  const preview = query.data
  const projection = financeProjection(preview)
  const hasShortfall = projection.shortfall > 0
  const openGuide = (next) => {
    guideTrigger.current = document.activeElement
    setGuide(next)
  }
  const closeGuide = () => {
    setGuide(null)
    requestAnimationFrame(() => {
      if (guideTrigger.current?.isConnected) guideTrigger.current.focus({ preventScroll: true })
    })
  }

  return <>
    <div className="grid min-w-0 items-start gap-5 xl:grid-cols-[minmax(0,1.3fr)_minmax(0,1fr)] xl:gap-6">
      <div className="flex min-w-0 flex-col gap-5">
        <FinanceSummary preview={preview} projection={projection} />
        <section aria-labelledby="finance-flow-title" className="rounded-card border border-line p-[18px]">
          <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
            <div><h2 id="finance-flow-title" className="text-h2 font-bold text-ink">예시 자금 흐름</h2><p className="mt-1 text-caption text-ink-sub">예시 기준일 {formatFinanceDate(preview.asOfDate)}</p></div>
            <div className="w-32"><SegmentedControl label="자금 흐름 예시 기간" items={FINANCE_PERIODS} value={days} onChange={setDays} /></div>
          </div>
          <FinanceFlowChart key={days} projection={projection} operatingMinimum={preview.operatingMinimum} />
          <p className="mt-1 text-caption text-ink-sub">마우스를 올리거나 그래프를 터치하면 날짜별 금액을 볼 수 있어요.</p>
          <div className={`mt-4 flex flex-col gap-2 rounded-card border border-line border-l-4 p-4 ${hasShortfall ? 'border-l-warning' : 'border-l-success'}`}>
            <div><Pill tone={hasShortfall ? 'amber' : 'ok'}>{hasShortfall ? '자금 확인' : '기준 충족'}</Pill></div>
            <p className="text-body font-bold text-ink">{hasShortfall ? `${formatCalendarDate(projection.lowest.date)}, 운영자금 ${formatFinanceAmount(projection.shortfall)}이 부족할 수 있어요` : '조회 기간에는 운영 기준 이상으로 유지돼요.'}</p>
            <P>최저 예상 잔액 {formatFinanceAmount(projection.lowest.balance)} · 운영 기준 {formatFinanceAmount(preview.operatingMinimum)}</P>
          </div>
          <div className="mt-3 flex flex-wrap items-center justify-between gap-2">
            <p className="text-caption text-ink-sub">예시 기준일 {formatFinanceDate(preview.asOfDate)}</p>
            <button type="button" onClick={() => openGuide('flow')} className="inline-flex min-h-11 items-center gap-1 rounded-input text-label font-bold text-woori-deep focus-visible:outline-2 focus-visible:outline-woori-blue">일자별 예정 내역<ChevronRight size={16} aria-hidden="true" /></button>
          </div>
        </section>
      </div>
      <div className="flex min-w-0 flex-col gap-5">
        <section aria-labelledby="finance-guide-title" className="flex flex-col gap-3">
          <h2 id="finance-guide-title" className="text-h2 font-bold text-ink">자금 상황에 맞는 금융 안내</h2>
          <FinanceGuideCard label="부족한 자금 준비" title="운영자금 대출 알아보기" description="정산 전 필요한 자금의 조건을 살펴봐요" onClick={() => openGuide('loan')} action="대출 상품 살펴보기" />
          <FinanceGuideCard label="여유자금 활용" title="단기 운용 상품 알아보기" description="다음 지출일까지 남는 자금 활용 · CMA 등" onClick={() => openGuide('surplus')} />
        </section>
        <Card tone="line" gap="gap-0" pad="px-[18px] py-1">
          <div className="flex items-center gap-3"><Link2 size={21} className="shrink-0 text-ink-sub" aria-hidden="true" /><ListRow title="정산 계좌 연결" onClick={() => openGuide('account')} /></div>
          <Divider />
          <div className="flex items-center gap-3"><CreditCard size={21} className="shrink-0 text-ink-sub" aria-hidden="true" /><ListRow title="사업자 카드 혜택" onClick={() => openGuide('card')} /></div>
        </Card>
        <p className="text-caption leading-relaxed text-ink-sub">대출 상품은 우리은행 공식 사이트에서 확인해요. 이 화면의 자금은 예시이며, 계좌 연결·맞춤 추천은 준비 중이에요.</p>
      </div>
    </div>
    <FinanceGuideSheet guide={guide} onClose={closeGuide} preview={preview} projection={projection} />
  </>
}

function FinanceSummary({ preview, projection }) {
  return <Card tone="tint" gap="gap-4" pad="p-5">
    <div className="flex flex-wrap items-start justify-between gap-2">
      <div><H2>{formatFinanceDate(projection.points.at(-1).date)} 예상 잔액</H2><p className="mt-1 text-caption text-ink-sub">예시 기준일 {formatFinanceDate(preview.asOfDate)} · {preview.days}일 후</p><p className="num mt-1 text-display font-bold text-ink">{formatFinanceAmount(projection.finalBalance)}</p></div>
    </div>
    <dl className="grid grid-cols-3 border-t border-woori-blue/15 pt-4">
      {[['현재 잔액', formatFinanceAmount(preview.openingBalance)], ['정산 예정', formatFinanceAmount(projection.settlement, true)], ['지출 예정', formatFinanceAmount(-projection.expense)]].map(([label, amount]) => <div key={label} className="min-w-0 px-1 text-center first:pl-0 last:pr-0 [&+div]:border-l [&+div]:border-woori-blue/15"><dt className="text-caption text-ink-sub">{label}</dt><dd className="num mt-1 break-words text-body font-bold text-ink sm:text-h2">{amount}</dd></div>)}
    </dl>
    <P>정산 예정액과 운영 지출을 함께 봐요.</P>
  </Card>
}

function FinanceGuideCard({ label, title, description, action, onClick }) {
  return <Card tone="line" gap="gap-3" className="border-l-4 border-l-woori-blue">
    <div><Pill>{label}</Pill></div>
    <div>
      <h3 className="text-h2 font-bold text-ink"><button type="button" onClick={onClick} className="flex min-h-11 w-full items-center justify-between gap-2 rounded-input text-left focus-visible:outline-2 focus-visible:outline-woori-blue">{title}<ChevronRight size={18} className="shrink-0 text-ink-sub" aria-hidden="true" /></button></h3>
      <P>{description}</P>
    </div>
    {action && <div className="flex flex-col gap-2"><FinanceBankLink>{action}</FinanceBankLink><p className="text-center text-caption text-ink-sub">우리은행 공식 사이트 · 새 창</p></div>}
  </Card>
}
