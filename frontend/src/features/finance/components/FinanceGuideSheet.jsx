import { Button, P, Pill } from '@/components/common/ui'
import { Sheet } from '@/components/ui/sheet'
import FinanceBankLink from './FinanceBankLink'

const GUIDES = {
  loan: { title: '운영자금 대출 안내', description: '정산 전에 필요한 자금을 준비하는 화면 예시예요.', heading: '자금이 필요한 시점을 먼저 확인해요', body: '자금이 부족한 날짜와 금액을 확인하고, 우리은행 공식 사이트에서 대출 상품을 살펴볼 수 있어요.', pending: '상품 정보와 신청 절차는 우리은행 공식 사이트에서 확인해 주세요.' },
  surplus: { title: '단기 운용 상품 안내', description: '다음 지출일까지 남는 자금을 살펴보는 유형 안내예요.', heading: '운영에 쓸 돈을 남기고 여유자금을 확인해요', body: '예시 자금의 모든 예정 지출을 반영한 최저 잔액에서 운영 기준을 뺀 금액만 여유액으로 살펴봐요. CMA 등 단기 운용 상품은 인출 시점과 상품별 조건을 먼저 확인해 주세요.', pending: '개별 상품·수익률 비교와 가입은 제공하지 않아요.' },
  card: { title: '사업자 카드 혜택', description: '매장 운영 지출에 맞는 카드를 살펴보는 화면 예시예요.', heading: '매장 운영 지출에 맞는 혜택을 살펴봐요', body: '발주·공과금 등 운영 지출 항목을 바탕으로 사업자 카드의 혜택을 비교할 수 있도록 구성할 예정이에요.', pending: '실제 카드 상품 조회와 신청은 준비 중이에요.' },
}

export default function FinanceGuideSheet({ guide, onClose }) {
  const detail = GUIDES[guide]
  return <Sheet open={Boolean(detail)} onOpenChange={(open) => { if (!open) onClose() }} title={detail?.title ?? '금융 안내'} description={detail?.description} footer={<Button onClick={onClose}>확인했어요</Button>}>
    {detail && <div className="flex flex-col gap-4 pb-3">
      <div><Pill>예시 화면</Pill></div>
      <h3 className="text-body font-bold text-ink">{detail.heading}</h3>
      <P>{detail.body}</P>
      <p className="rounded-input bg-surface-muted p-3 text-label text-ink-sub">{detail.pending}</p>
      {guide === 'loan' && <FinanceBankLink />}
    </div>}
  </Sheet>
}
