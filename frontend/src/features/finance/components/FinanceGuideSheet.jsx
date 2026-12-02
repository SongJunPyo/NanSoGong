import { Button, Card, KV, P, Pill } from '@/components/common/ui'
import { Sheet } from '@/components/ui/sheet'
import { formatCalendarDate } from '@/utils/format'
import { formatFinanceAmount, formatFinanceDate } from '../financeModel'
import FinanceBankLink from './FinanceBankLink'

const GUIDES = {
  loan: { title: '운영자금 대출 안내', description: '정산 전에 필요한 자금을 준비하는 화면 예시예요.', heading: '자금이 필요한 시점을 먼저 확인해요', body: '자금이 부족한 날짜와 금액을 확인하고, 우리은행 공식 사이트에서 대출 상품을 살펴볼 수 있어요.', pending: '상품 정보와 신청 절차는 우리은행 공식 사이트에서 확인해 주세요.' },
  surplus: { title: '단기 운용 상품 안내', description: '다음 지출일까지 남는 자금을 살펴보는 화면 예시예요.', heading: '운영에 쓸 돈을 남기고 여유자금을 확인해요', body: '예정된 발주·운영 비용과 자금이 필요한 날짜를 확인한 뒤, CMA 등 단기 운용 상품을 살펴볼 수 있도록 구성할 예정이에요.', pending: '실제 상품 정보·수익률 조회와 가입은 준비 중이에요.' },
  account: { title: '정산 계좌 연결', description: '매출 정산금을 받는 계좌를 관리하는 화면 예시예요.', heading: '정산 예정액과 입금 일정을 한곳에서', body: '정산 계좌를 연결하면 현재 잔액과 앞으로 들어올 정산금을 함께 확인하는 흐름으로 구성할 예정이에요.', pending: '계좌 연결과 잔액 조회는 준비 중이에요.' },
  card: { title: '사업자 카드 혜택', description: '매장 운영 지출에 맞는 카드를 살펴보는 화면 예시예요.', heading: '매장 운영 지출에 맞는 혜택을 살펴봐요', body: '발주·공과금 등 운영 지출 항목을 바탕으로 사업자 카드의 혜택을 비교할 수 있도록 구성할 예정이에요.', pending: '실제 카드 상품 조회와 신청은 준비 중이에요.' },
  flow: { title: '일자별 자금 흐름' },
}

export default function FinanceGuideSheet({ guide, onClose, preview, projection }) {
  const detail = GUIDES[guide]
  const hasShortfall = projection.shortfall > 0
  const description = guide === 'flow' ? `${formatFinanceDate(preview.asOfDate)} 기준의 예시예요. 실제 계좌 내역이 아니에요.` : detail?.description
  return <Sheet open={Boolean(detail)} onOpenChange={(open) => { if (!open) onClose() }} title={detail?.title ?? '금융 안내'} description={description} footer={<Button onClick={onClose}>확인했어요</Button>}>
    {detail && <div className="flex flex-col gap-4 pb-3">
      <div><Pill>예시 화면</Pill></div>
      {guide === 'flow' ? <>
        <Card tone="tint"><KV label="현재 잔액" value={formatFinanceAmount(preview.openingBalance)} /><KV label="운영 기준" value={formatFinanceAmount(preview.operatingMinimum)} /></Card>
        <div className="overflow-x-auto">
          <table className="w-full text-right text-caption sm:text-label">
            <caption className="sr-only">{preview.days}일 정산·지출·잔액 예시</caption>
            <thead className="text-ink-sub"><tr className="border-b border-line"><th scope="col" className="py-3 text-left font-medium">날짜</th><th scope="col" className="font-medium">정산 예정</th><th scope="col" className="font-medium">지출 예정</th><th scope="col" className="font-medium">예상 잔액</th></tr></thead>
            <tbody>{projection.points.slice(1).map((point) => <tr key={point.date} className="border-b border-line"><th scope="row" className="py-3 text-left font-normal text-ink-sub">{formatCalendarDate(point.date)}</th><td className="num text-woori-deep">{formatFinanceAmount(point.settlement, true)}</td><td className="num text-ink-sub">{formatFinanceAmount(-point.expense)}</td><td className={`num font-bold ${point.balance < preview.operatingMinimum ? 'text-warning' : 'text-ink'}`}>{formatFinanceAmount(point.balance)}</td></tr>)}</tbody>
          </table>
        </div>
      </> : <>
        <h3 className="text-body font-bold text-ink">{detail.heading}</h3>
        <P>{guide === 'loan' && !hasShortfall ? '이 예시에는 운영 기준보다 부족한 금액이 없어요. 상품 정보가 필요하면 우리은행 공식 사이트에서 확인할 수 있어요.' : detail.body}</P>
        {guide === 'loan' && (hasShortfall ? <Card tone="tint"><KV label="자금 확인일 예시" value={formatCalendarDate(projection.lowest.date)} /><KV label="운영 기준보다 부족한 금액" value={formatFinanceAmount(projection.shortfall)} /></Card> : <Card tone="ok"><P tone="ok">조회 기간에는 운영 기준 이상으로 유지돼요.</P></Card>)}
        <p className="rounded-input bg-surface-muted p-3 text-label text-ink-sub">{detail.pending}</p>
        {guide === 'loan' && <FinanceBankLink />}
      </>}
    </div>}
  </Sheet>
}
