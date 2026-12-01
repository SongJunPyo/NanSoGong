import { useQuery } from '@tanstack/react-query'
import * as couponApi from '@/api/coupon'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import { promotionsQueryOptions, promotionPerformanceQueryOptions, promotionRedemptionsQueryOptions } from './coupon-read-queries'
import * as mock from './mock'

// TODO 서버 API가 생기면 queryFn 을 api.js 함수로 바꾼다 (화면 코드는 그대로)
//   예) queryFn: () => getInventory(storeId)
// queryKey 에 storeId 를 넣어 매장별로 캐시를 나눈다 (useStoreSelection 주석 참고)
const useMockQuery = (key, data) => {
  const storeId = useStoreSelection((s) => s.storeId)
  return useQuery({ queryKey: [...key, storeId], queryFn: async () => data, initialData: data })
}

export const usePromotion = () => useMockQuery(['coupon', 'promotion'], mock.promotion)

/**
 * 에이전트가 추천해 승인을 기다리는 프로모션 — 프로모션 화면 목록 · 헤더 프로모션 아이콘 숫자가 함께 쓴다
 * TODO 서버 API가 생기면 승인 대기(PENDING) 추천 목록을 받는다. 지금은 목업 추천 1건
 */
export const usePendingPromotions = () => {
  const { data: p } = usePromotion()
  return [p]
}

export function useCouponReadScope() {
  const memberId = useAuthStore((s) => s.user?.memberId)
  const sessionEpoch = useAuthStore((s) => s.sessionEpoch)
  const storeId = useStoreSelection((s) => s.storeId)
  return { memberId, sessionEpoch, storeId }
}

export function usePromotions(params) {
  return useQuery(promotionsQueryOptions(couponApi, useCouponReadScope(), params))
}

export function usePromotionPerformance(couponId, range) {
  return useQuery(promotionPerformanceQueryOptions(couponApi, useCouponReadScope(), couponId, range))
}

export function usePromotionRedemptions(couponId, range, page) {
  return useQuery(promotionRedemptionsQueryOptions(couponApi, useCouponReadScope(), couponId, range, page))
}
