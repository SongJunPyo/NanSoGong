import { Sheet } from '@/components/ui/sheet'
import FinanceBusinessCards from './FinanceBusinessCards'

export default function FinanceGuideSheet({ guide, onClose }) {
  return <Sheet open={guide === 'card'} onOpenChange={(open) => { if (!open) onClose() }} title="카페 지출에 맞는 사업자 카드" description="자주 쓰는 업종의 혜택을 비교하고 발급사에서 신청해요.">
    {guide === 'card' && <FinanceBusinessCards />}
  </Sheet>
}
