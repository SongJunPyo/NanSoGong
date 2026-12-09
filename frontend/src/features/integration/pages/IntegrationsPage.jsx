import { Screen } from '@/components/common/layout'
import { useStoreScope } from '@/hooks/useStoreScope'
import FinanceIntegrationCard from '@/features/integration/components/FinanceIntegrationCard'
import TossPosCard from '@/features/integration/components/TossPosCard'

/** 53 POS 서비스 연동 (UF-03 6~8). 토스 POS 카드는 API 연결(#351), 금융 카드는 서버 연동 상태 표시만. 쇼핑몰은 외부 쇼핑몰 연동(#465)에서 */
export default function IntegrationsPage() {
  const { memberId, epoch, storeId } = useStoreScope()
  return (
    <Screen title="POS 서비스 연동">
      {/* 회원 · 세션 · 매장이 바뀌면 입력 · 오류를 처음부터 */}
      <TossPosCard key={`${memberId}:${epoch}:${storeId}`} />
      <FinanceIntegrationCard />
    </Screen>
  )
}
