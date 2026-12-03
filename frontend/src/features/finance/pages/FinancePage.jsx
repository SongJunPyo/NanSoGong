import { useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { ChevronRight, CreditCard, Link2 } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Card, Divider, ListRow, P, Pill } from '@/components/common/ui'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import FinanceTabs from '../components/FinanceTabs'
import FinanceCashflowCalendar from '../components/FinanceCashflowCalendar'
import FinanceGuideSheet from '../components/FinanceGuideSheet'
import FinanceBankLink from '../components/FinanceBankLink'
import FinanceAccountsSheet from '../components/FinanceAccountsSheet'
import FinanceGuidanceSheet from '../components/FinanceGuidanceSheet'

export default function FinancePage() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  return <Screen title="금융" back={false} tab wide compact>
    <FinanceTabs />
    <div className="flex flex-wrap items-center gap-2"><Pill>저장된 입출금</Pill><p className="text-caption text-ink-sub">연동 수신 기록 기준 · 실제 은행 자동 수집 검증 전이에요.</p></div>
    {memberId && storeId ? <FinanceContent key={`${memberId}:${epoch}:${storeId}`} /> : <Card><P>자금 화면을 볼 매장을 먼저 선택해 주세요.</P><Link to="/" className="font-bold text-woori-deep">홈에서 매장 선택</Link></Card>}
  </Screen>
}

function FinanceContent() {
  const [guide, setGuide] = useState(null)
  const guideTrigger = useRef(null)
  const openGuide = (next) => { guideTrigger.current = document.activeElement; setGuide(next) }
  const closeGuide = () => {
    setGuide(null)
    requestAnimationFrame(() => { if (guideTrigger.current?.isConnected) guideTrigger.current.focus({ preventScroll: true }) })
  }
  return <>
    <FinanceCashflowCalendar />
    <section aria-labelledby="finance-guide-title" className="flex flex-col gap-3">
      <h2 id="finance-guide-title" className="text-h2 font-bold text-ink">자금 상황에 맞는 금융 안내</h2>
      <FinanceGuideCard label="부족한 자금 준비" title="자금 상황별 금융 상품 후보" description="예시 자금의 부족 시점·용도에 맞는 후보와 근거를 살펴봐요" onClick={() => openGuide('guidance')} action="대출 상품 살펴보기" />
      <FinanceGuideCard label="여유자금 활용" title="단기 운용 상품 알아보기" description="다음 지출일까지 남는 자금 활용 · CMA 등" onClick={() => openGuide('surplus')} />
    </section>
    <Card tone="line" gap="gap-0" pad="px-[18px] py-1">
      <div className="flex items-center gap-3"><Link2 size={21} className="shrink-0 text-ink-sub" aria-hidden="true" /><ListRow title="정산 계좌 관리" onClick={() => openGuide('account')} /></div>
      <Divider />
      <div className="flex items-center gap-3"><CreditCard size={21} className="shrink-0 text-ink-sub" aria-hidden="true" /><ListRow title="사업자 카드 혜택" onClick={() => openGuide('card')} /></div>
    </Card>
    <p className="text-caption leading-relaxed text-ink-sub">상품 후보는 독립된 데모 자금 기준이에요. 실제 계좌 연결·심사·가입은 제공하지 않아요. 저장 입출금은 POS 매출과 합산하지 않아요.</p>
    <FinanceGuideSheet guide={guide} onClose={closeGuide} />
    <FinanceAccountsSheet open={guide === 'account'} onClose={closeGuide} />
    <FinanceGuidanceSheet open={guide === 'guidance'} onClose={closeGuide} />
  </>
}

function FinanceGuideCard({ label, title, description, action, onClick }) {
  return <Card tone="line" gap="gap-3" className="border-l-4 border-l-woori-blue">
    <div><Pill>{label}</Pill></div>
    <div>
      <h3 className="text-h2 font-bold text-ink"><button type="button" onClick={onClick} className="flex min-h-11 w-full items-center justify-between gap-2 rounded-input text-left focus-visible:outline-2 focus-visible:outline-woori-blue">{title}<ChevronRight size={18} className="shrink-0 text-ink-sub" aria-hidden="true" /></button></h3>
      <P>{description}</P>
    </div>
    {action && <div className="flex flex-col gap-2"><FinanceBankLink>{action}</FinanceBankLink><p className="text-center text-caption text-ink-sub">우리은행 공식 사이트 · 새 창</p><button type="button" onClick={onClick} className="min-h-11 self-start rounded-input px-1 text-caption font-bold text-woori-deep">예시 자금으로 후보·근거 보기 ›</button></div>}
  </Card>
}
