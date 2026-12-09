import { Navigate } from 'react-router-dom'
import { SUGGESTION_LIST } from '@/features/purchase/useBackToList'

/**
 * 24 발주 제안 — 목록은 발주 현황(26-0)의 [검토 대기] 탭으로 합쳤다.
 *   옛 주소(홈 · 알림 · 매출 분석 · 보류함 링크, 이미 보낸 알림)가 깨지지 않게 그 탭으로 바꿔 넣는다
 */
export default function OrderRecommendationPage() {
  return <Navigate to={SUGGESTION_LIST} replace />
}
