import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'

/**
 * 화면 공통 조회 범위: 로그인한 회원 · 로그인 세션 번호(epoch) · 선택한 매장.
 * 서버 데이터 캐시를 이 셋으로 나눠 다른 매장 · 이전 로그인의 데이터를 보여 주지 않는다. 화면마다 따로 읽지 않는다.
 */
export function useStoreScope() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  return { memberId, epoch, storeId }
}
