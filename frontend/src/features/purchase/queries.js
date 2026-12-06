import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { confirmDelivery, getDeliveries, getOrders, registerDirectOrder } from '@/api/purchase'
import { useStoreSelection } from '@/store/useStoreSelection'
import * as mock from './mock'

// 발주 현황 · 직접 주문 등록 · 입고 확인 목업 (서버 API 전). 발주 제안 · 주문 대기는 suggestionQueries.js (서버 API)
// queryKey 에 storeId 를 넣어 매장별로 캐시를 나눈다 (useStoreSelection 주석 참고)

// 발주 현황 · 입고는 화면 사이에 바뀌므로(입고 확정 → 상태 변경) 목업 API(api/purchase.js)를 거친다
export const useOrders = () => {
  const storeId = useStoreSelection((s) => s.storeId)
  return useQuery({ queryKey: ['purchase', 'orders', storeId], queryFn: () => getOrders(storeId), initialData: mock.orders, initialDataUpdatedAt: 0 })
}

/** 직접 주문 등록 (26-1) — 끝나면 발주 현황 · 입고 줄을 다시 불러온다 */
export const useRegisterDirectOrder = () => {
  const storeId = useStoreSelection((s) => s.storeId)
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: ({ requestId, orderId, detail }) => registerDirectOrder(storeId, requestId, orderId, detail),
    onSettled: () => {
      queryClient.invalidateQueries({ queryKey: ['purchase', 'orders', storeId] })
      queryClient.invalidateQueries({ queryKey: ['purchase', 'deliveries', storeId] })
    },
  })
}

/** 오늘 도착해서 아직 다 확인하지 않은 입고 줄 */
export const useDeliveries = () => {
  const storeId = useStoreSelection((s) => s.storeId)
  return useQuery({ queryKey: ['purchase', 'deliveries', storeId], queryFn: () => getDeliveries(storeId) })
}

/** 입고 확정 — 끝나면 발주 현황 · 입고 줄을 다시 불러온다 (실제 재고 반영은 #162 입고 API 연결 때) */
export const useConfirmDelivery = () => {
  const storeId = useStoreSelection((s) => s.storeId)
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: ({ requestId, lines }) => confirmDelivery(storeId, requestId, lines),
    onSettled: () => {
      queryClient.invalidateQueries({ queryKey: ['purchase', 'orders', storeId] })
      queryClient.invalidateQueries({ queryKey: ['purchase', 'deliveries', storeId] })
    },
  })
}
