import { useLocation, useSearchParams } from 'react-router-dom'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import MenuPage from './MenuPage'
import MenuLinkedSuggestion from '@/features/menu/components/MenuLinkedSuggestion'
import { withoutMenuSuggestion } from '@/features/menu/menuSuggestionReviewModel'

// 기존 추천 주소와 제안 버전 링크는 메뉴 관리 화면에서 계속 연다.
/** 회원 · 세션 · 매장이 바뀌면 화면 상태(진행 중 작업 · 열린 추천)를 처음부터 */
export default function MenuRecommendPage() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  const [searchParams, setSearchParams] = useSearchParams()
  const location = useLocation()
  const scope = `${memberId}:${epoch}:${storeId}`
  return <>
    <MenuPage key={scope} />
    {searchParams.has('suggestionId') && <MenuLinkedSuggestion key={location.key} rawId={searchParams.get('suggestionId')} scope={scope} storeId={storeId} onClose={() => {
      setSearchParams(withoutMenuSuggestion(searchParams), { replace: true })
    }} />}
  </>
}
