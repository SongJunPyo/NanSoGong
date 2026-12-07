import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { purchaseApi } from '@/api/purchase'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import { useSuppliers } from '@/features/inventory/queries'
import { useMallConnections } from '@/features/integration/mallConnectQueries'
import { jobView } from './suggestionModel'

// 발주 제안 · 주문 대기 서버 API (#463 · #464 · #466).
// 캐시는 회원 · 세션 · 매장으로 나눈다 (다른 매장 · 이전 로그인의 자료를 보여 주지 않는다).
// 결정 · 품목 빼기는 입고 예정 · 발주 필요량을 바꾸므로 재고 쿼리(inventory-server)도 다시 읽는다.

function useScope() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  return { storeId, memberId, epoch, ready: Boolean(memberId && storeId), root: ['purchase-server', memberId, epoch, storeId] }
}

function useRefresh(scope) {
  const client = useQueryClient()
  return () => {
    client.invalidateQueries({ queryKey: scope.root })
    client.invalidateQueries({ queryKey: ['inventory-server', scope.memberId, scope.epoch, scope.storeId] })
  }
}

/** [발주 신청] — 품목 하나의 AI 제안을 시작한다. 응답은 startOutcome 으로 다음 화면을 고른다 */
export function useStartSuggestion() {
  const scope = useScope()
  const refresh = useRefresh(scope)
  return useMutation({ mutationFn: (itemId) => purchaseApi.startSuggestion(scope.storeId, [Number(itemId)]), onSettled: refresh })
}

/** AI 작업 진행. 끝나면(성공 · 실패) 더 묻지 않는다. 조회 실패(403 · 404 · 네트워크)도 멈춘다 */
export function useSuggestionJob(jobId) {
  const scope = useScope()
  return useQuery({
    queryKey: [...scope.root, 'job', String(jobId)],
    queryFn: ({ signal }) => purchaseApi.getAgentJob(scope.storeId, jobId, { signal }),
    enabled: scope.ready && Boolean(jobId),
    refetchOnWindowFocus: false,
    refetchInterval: (query) => (query.state.status === 'error' || jobView(query.state.data).state !== 'running' ? false : 2000),
  })
}

export function usePurchaseSuggestion(suggestionId) {
  const scope = useScope()
  return useQuery({
    queryKey: [...scope.root, 'suggestion', String(suggestionId)],
    queryFn: ({ signal }) => purchaseApi.getSuggestion(scope.storeId, suggestionId, { signal }),
    enabled: scope.ready && Boolean(suggestionId),
  })
}

/** 결정 전(검토 대기 · 보류) 발주 제안 목록 */
export function useOpenPurchaseSuggestions() {
  const scope = useScope()
  return useQuery({
    queryKey: [...scope.root, 'suggestions', 'open'],
    queryFn: ({ signal }) => purchaseApi.getOpenSuggestions(scope.storeId, { signal }),
    enabled: scope.ready,
    select: (page) => page?.content ?? [],
  })
}

/** 수량 고치기 → 새 버전 (응답 = 새 제안) */
export function useEditSuggestion() {
  const scope = useScope()
  const refresh = useRefresh(scope)
  return useMutation({
    mutationFn: ({ suggestionId, ...body }) => purchaseApi.editSuggestion(scope.storeId, suggestionId, body),
    onSettled: refresh,
  })
}

/** 승인 · 보류 · 반려 */
export function useDecideSuggestion() {
  const scope = useScope()
  const refresh = useRefresh(scope)
  return useMutation({
    mutationFn: ({ suggestionId, ...body }) => purchaseApi.decideSuggestion(scope.storeId, suggestionId, body),
    onSettled: refresh,
  })
}

/** 쇼핑몰별 주문 대기 */
export function useOrderQueues() {
  const scope = useScope()
  return useQuery({
    queryKey: [...scope.root, 'queues'],
    queryFn: ({ signal }) => purchaseApi.getQueues(scope.storeId, { signal }),
    enabled: scope.ready,
  })
}

export function useRemoveQueueLine() {
  const scope = useScope()
  const refresh = useRefresh(scope)
  return useMutation({
    mutationFn: ({ purchaseOrderId, lineId }) => purchaseApi.removeQueueLine(scope.storeId, purchaseOrderId, lineId),
    onSettled: refresh,
  })
}

/** 후보의 쇼핑몰 이름을 찾을 재료: 이 매장 거래처 + 제휴 쇼핑몰 목록. 못 읽어도 화면은 번호로 보여 준다 */
export function useCandidateNames() {
  const suppliers = useSuppliers()
  const malls = useMallConnections()
  return { suppliers: suppliers.data ?? [], malls: malls.data ?? [] }
}
