import { Screen } from '@/components/common/layout'
import { Button, Card, HeadRow, KV, P, Pill } from '@/components/common/ui'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import TossPosCard from '@/features/integration/components/TossPosCard'
import MallConnectCards from '@/features/integration/components/MallConnectCard'

/** 53 연동 관리 (UF-03 6~8). 토스 POS(#351) · 제휴 쇼핑몰(#465) 카드는 API 연결, 금융 카드는 아직 목업 */
export default function IntegrationsPage() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  return (
    <Screen title="연동 관리">
      {/* 회원 · 세션 · 매장이 바뀌면 입력 · 오류를 처음부터 */}
      <TossPosCard key={`${memberId}:${epoch}:${storeId}`} />
      <MallConnectCards key={`mall:${memberId}:${epoch}:${storeId}`} />
      <Card tone="warn">
        <HeadRow title="금융 연동 (마이데이터)" size="text-base">
          <Pill tone="warnWhite">실패</Pill>
        </HeadRow>
        <KV label="마지막 성공" value="11.17 23:00" />
        <P>
          그 뒤 입출금은 ‘없음’이 아니라 ‘확인 불가’로 표시돼요. 매출 조회와 직접 입력한 비용 분석은 계속 쓸 수 있어요.
        </P>
        <Button to="/onboarding/connect/auth">정보 보완 후 다시 연결</Button>
      </Card>
    </Screen>
  )
}
