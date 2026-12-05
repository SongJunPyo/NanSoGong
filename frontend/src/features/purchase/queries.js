import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import {
  approveRecommendation, confirmDelivery, confirmStockOrder, getDeliveries, getOrders, getRecommendation, openStockOrder, registerDirectOrder,
  requestStockOrder,
} from '@/api/purchase'
import { useStoreSelection } from '@/store/useStoreSelection'
import * as mock from './mock'

// TODO 서버 API가 생기면 queryFn 을 api.js 함수로 바꾼다 (화면 코드는 그대로)
//   예) queryFn: () => getInventory(storeId)
// queryKey 에 storeId 를 넣어 매장별로 캐시를 나눈다 (useStoreSelection 주석 참고)
const useMockQuery = (key, data) => {
  const storeId = useStoreSelection((s) => s.storeId)
  return useQuery({ queryKey: [...key, storeId], queryFn: async () => data, initialData: data })
}

// 발주 추천은 승인하면 상태가 바뀌므로(승인 대기 → 승인됨) 목업 API 를 거친다
export const useOrderRecommendation = () => {
  const storeId = useStoreSelection((s) => s.storeId)
  return useQuery({
    queryKey: ['purchase', 'orderRecommendation', storeId],
    queryFn: () => getRecommendation(storeId),
    initialData: { ...mock.orderRecommendation, status: 'pending', approvedIds: [] },
    initialDataUpdatedAt: 0,
  })
}

/** 발주 승인 — 끝나면 추천 · 발주 현황 · 입고 줄을 다시 불러온다 */
export const useApproveRecommendation = () => {
  const storeId = useStoreSelection((s) => s.storeId)
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: ({ requestId, itemIds }) => approveRecommendation(storeId, requestId, itemIds),
    onSettled: () => {
      queryClient.invalidateQueries({ queryKey: ['purchase', 'orderRecommendation', storeId] })
      queryClient.invalidateQueries({ queryKey: ['purchase', 'orders', storeId] })
      queryClient.invalidateQueries({ queryKey: ['purchase', 'deliveries', storeId] })
    },
  })
}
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

/** 재고 화면 발주안 주문 (목업) — 끝나면 발주 현황 · 입고 줄을 다시 불러온다 */
export const useRequestStockOrder = () => {
  const storeId = useStoreSelection((s) => s.storeId)
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: ({ requestId, plan }) => requestStockOrder(storeId, requestId, plan),
    onSettled: () => {
      queryClient.invalidateQueries({ queryKey: ['purchase', 'orders', storeId] })
      queryClient.invalidateQueries({ queryKey: ['purchase', 'deliveries', storeId] })
    },
  })
}

/** 재고 화면 발주의 주문 마침 ([결제했어요] · [주문했어요]) — 끝나면 발주 현황 · 입고 줄을 다시 불러온다 */
export const useConfirmStockOrder = () => {
  const storeId = useStoreSelection((s) => s.storeId)
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: ({ requestId, orderId }) => confirmStockOrder(storeId, requestId, orderId),
    onSettled: () => {
      queryClient.invalidateQueries({ queryKey: ['purchase', 'orders', storeId] })
      queryClient.invalidateQueries({ queryKey: ['purchase', 'deliveries', storeId] })
    },
  })
}

/** 이 품목의 진행 중인 재고 화면 발주 (있으면 [발주 신청] 대신 그 발주로 잇는다). 없으면 null */
export const useOpenStockOrder = (itemId) => openStockOrder(useOrders().data, itemId)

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
export const usePriceCompare = (itemId) =>
  useMockQuery(['purchase', 'priceCompare', itemId], mock.priceCompare[itemId] ?? null)
export const useAgentOrderSettings = () => useMockQuery(['purchase', 'agentOrderSettings'], mock.agentOrderSettings)
export const useAgentOrder = () => useMockQuery(['purchase', 'agentOrder'], mock.agentOrder)
