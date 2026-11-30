import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { endPromotion, getPromotions } from '@/api/coupon'
import { useStoreSelection } from '@/store/useStoreSelection'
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

const promotionsKey = (storeId) => ['coupon', 'promotions', storeId]

export const usePromotions = () => {
  const storeId = useStoreSelection((s) => s.storeId)
  return useQuery({ queryKey: promotionsKey(storeId), queryFn: () => getPromotions(storeId) })
}

/** 운영 종료 — 끝나면 프로모션 목록과 홈 캘린더를 다시 불러온다 */
export const useEndPromotion = () => {
  const storeId = useStoreSelection((s) => s.storeId)
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (promotionId) => endPromotion(storeId, promotionId),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: promotionsKey(storeId) })
      queryClient.invalidateQueries({ queryKey: ['home', 'events', storeId] })
    },
  })
}
