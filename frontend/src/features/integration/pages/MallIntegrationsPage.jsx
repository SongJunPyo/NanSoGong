import { Screen } from '@/components/common/layout'
import { useStoreScope } from '@/hooks/useStoreScope'
import MallConnectCards from '@/features/integration/components/MallConnectCard'

/** 53-2 외부 쇼핑몰 연동 (#465). 제휴 쇼핑몰(새벽곳간 · 한바구니)에 "난소공과 연결하기"로 연결 · 다시 연결 · 끊기 */
export default function MallIntegrationsPage() {
  const { memberId, epoch, storeId } = useStoreScope()
  return (
    <Screen title="외부 쇼핑몰 연동">
      {/* 회원 · 세션 · 매장이 바뀌면 처음부터 */}
      <MallConnectCards key={`${memberId}:${epoch}:${storeId}`} />
    </Screen>
  )
}
