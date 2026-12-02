import { useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { ChevronRight, CreditCard, Link2 } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Button, Card, Divider, H2, ListRow, P, Pill } from '@/components/common/ui'
import { InlineError } from '@/components/ui/inline-error'
import { SegmentedControl } from '@/components/ui/segmented-control'
import StoreSwitcher from '@/features/home/components/StoreSwitcher'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import { formatCalendarDate } from '@/utils/format'
import FinanceFlowChart from '../components/FinanceFlowChart'
import FinanceGuideSheet from '../components/FinanceGuideSheet'
import { FINANCE_PERIODS, financeProjection, formatFinanceAmount } from '../financeModel'
import { useFinancePreview } from '../queries'

export default function FinancePage() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  return <Screen title="우리 매장 자금 관리" eyebrow={<StoreSwitcher />} back={false} tab wide compact>
    <div className="flex flex-wrap items-center gap-2 text-caption text-ink-sub"><Pill>예시 화면</Pill><span>설명용 예시 금액이에요. 실제 계좌·예측 데이터가 아니에요.</span></div>
    {memberId && storeId ? <FinanceContent key={`${memberId}:${epoch}:${storeId}`} />
      : <Card tone="line"><P>금융 화면을 볼 매장을 먼저 선택해 주세요.</P><Link to="/" className="min-h-11 content-center font-bold text-woori-deep">홈에서 매장 선택</Link></Card>}
  </Screen>
}

function FinanceContent() {
  const [days, setDays] = useState(7)
  const [guide, setGuide] = useState(null)
  const chartRef = useRef(null)
  const guideTrigger = useRef(null)
  const query = useFinancePreview(days)
  if (query.isPending) return <p role="status" className="py-12 text-label text-ink-sub">금융 예시 화면을 불러오고 있어요.</p>
  if (query.isError) return <Card tone="line"><InlineError>{query.error.message}</InlineError><Button variant="outline" onClick={() => query.refetch()}>다시 보기</Button></Card>
  const preview = query.data
  const projection = financeProjection(preview)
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
  const showFlow = () => {
    const reduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches
    chartRef.current?.scrollIntoView({ behavior: reduced ? 'instant' : 'smooth', block: 'start' })
    chartRef.current?.focus({ preventScroll: true })
  }

  return <>
    <div className="grid min-w-0 items-start gap-5 xl:grid-cols-[minmax(0,1.3fr)_minmax(0,1fr)] xl:gap-6">
      <div className="flex min-w-0 flex-col gap-5">
        <FinanceSummary preview={preview} projection={projection} onFlow={showFlow} />
        <section ref={chartRef} tabIndex={-1} aria-labelledby="finance-flow-title" className="scroll-mt-28 rounded-card border border-line p-[18px] outline-none focus-visible:ring-2 focus-visible:ring-woori-blue">
          <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
            <h2 id="finance-flow-title" className="text-h2 font-bold text-ink">앞으로의 자금 흐름</h2>
            <div className="w-32"><SegmentedControl label="자금 흐름 예시 기간" items={FINANCE_PERIODS} value={days} onChange={setDays} /></div>
          </div>
          <FinanceFlowChart projection={projection} operatingMinimum={preview.operatingMinimum} />
          <div className="mt-4 flex flex-col gap-2 rounded-card border border-line border-l-4 border-l-warning p-4">
            <div><Pill tone="amber">자금 확인</Pill></div>
            <p className="text-body font-bold text-ink">{formatCalendarDate(projection.lowest.date)}, 운영자금 {formatFinanceAmount(projection.shortfall)}이 부족할 수 있어요</p>
            <P>예상 잔액 {formatFinanceAmount(projection.lowest.balance)} · 운영 기준 {formatFinanceAmount(preview.operatingMinimum)}</P>
          </div>
          <div className="mt-3 flex flex-wrap items-center justify-between gap-2">
            <p className="text-caption text-ink-sub">2026년 {formatCalendarDate(preview.asOfDate)} 기준 예시</p>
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
        <p className="text-caption leading-relaxed text-ink-sub">금융 상품·계좌 연결은 안내 화면만 제공해요. 실제 조회·추천·가입·대출 신청은 준비 중이에요.</p>
      </div>
    </div>
    <FinanceGuideSheet guide={guide} onClose={closeGuide} preview={preview} projection={projection} />
  </>
}

function FinanceSummary({ preview, projection, onFlow }) {
  return <Card tone="tint" gap="gap-4" pad="p-5">
    <div className="flex flex-wrap items-start justify-between gap-2">
      <div><H2>{preview.days}일 뒤 예상 잔액</H2><p className="num mt-1 text-display font-bold text-ink">{formatFinanceAmount(projection.finalBalance)}</p></div>
      <button type="button" onClick={onFlow} className="inline-flex min-h-11 items-center gap-1 rounded-input text-label font-bold text-woori-deep focus-visible:outline-2 focus-visible:outline-woori-blue">자금 흐름 확인<ChevronRight size={16} aria-hidden="true" /></button>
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
    {action && <Button onClick={onClick}>{action}</Button>}
  </Card>
}
