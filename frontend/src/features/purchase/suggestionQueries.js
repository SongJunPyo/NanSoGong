import { useInfiniteQuery, useMutation, useQueries, useQuery, useQueryClient } from '@tanstack/react-query'
import { purchaseApi } from '@/api/purchase'
import { useStoreScope } from '@/hooks/useStoreScope'
import { pollAgentJob } from '@/utils/agentJob'
import { aiJobScope, useAiJobNoticeStore } from '@/store/useAiJobNoticeStore'
import { useSuppliers } from '@/features/inventory/queries'
import { useMallConnections } from '@/features/integration/mallConnectQueries'
import {
  ACTIVE_ORDER_STATUSES, DONE_ORDER_STATUSES, isListedOrder, jobView, openSuggestionByItem, orderView, startOutcome,
} from './suggestionModel'

// 발주 제안 · 주문 대기 서버 API (#463 · #464 · #466).
// 캐시는 회원 · 세션 · 매장으로 나눈다 (다른 매장 · 이전 로그인의 자료를 보여 주지 않는다).
// 결정 · 품목 빼기는 입고 예정 · 발주 필요량을 바꾸므로 재고 쿼리(inventory-server)도 다시 읽는다.

function useScope() {
  const { memberId, epoch, storeId } = useStoreScope()
  return { storeId, memberId, epoch, ready: Boolean(memberId && storeId), root: ['purchase-server', memberId, epoch, storeId] }
}

function useRefresh(scope) {
  const client = useQueryClient()
  return () => {
    client.invalidateQueries({ queryKey: scope.root })
    client.invalidateQueries({ queryKey: ['inventory-server', scope.memberId, scope.epoch, scope.storeId] })
  }
}

/** [발주 추천 받기] — 품목 하나(번호) 또는 여러 개(번호 배열, 최대 20개: AI 발주 추천의 [주문하기])의 AI 제안을 시작한다.
 *   응답은 startOutcome 으로 다음 화면을 고른다
 *   새 작업이면 번호를 기기에 남겨 화면을 떠나도 끝나면 AI 도우미가 알린다 (AiJobAlerts) */
export function useStartSuggestion() {
  const scope = useScope()
  const refresh = useRefresh(scope)
  const rememberJob = useAiJobNoticeStore((state) => state.rememberJob)
  return useMutation({
    mutationFn: (itemIds) => purchaseApi.startSuggestion(scope.storeId, [].concat(itemIds).map(Number)),
    onSuccess: (data, itemIds) => {
      for (const itemId of [].concat(itemIds)) {
        const next = startOutcome(data, itemId)
        if (next.kind === 'job') rememberJob(aiJobScope(scope.memberId, scope.storeId), 'PURCHASE', next.jobId)
      }
    },
    onSettled: refresh,
  })
}

/** 단골 가게 대안 탐색 (#423) — 제휴 쇼핑몰에서 대신 살 곳을 AI 가 찾는다. 응답 = AI 작업. [발주 추천 받기]처럼 번호를 기기에 남긴다 */
export function useSearchAlternatives() {
  const scope = useScope()
  const refresh = useRefresh(scope)
  const rememberJob = useAiJobNoticeStore((state) => state.rememberJob)
  return useMutation({
    mutationFn: (suggestionId) => purchaseApi.searchAlternatives(scope.storeId, suggestionId),
    onSuccess: (job) => {
      if (job?.jobId) rememberJob(aiJobScope(scope.memberId, scope.storeId), 'PURCHASE', job.jobId)
    },
    onSettled: refresh,
  })
}

/** 다시 추천받기 — 응답은 AI 작업(jobId) 또는 단골 가게의 새 제안(suggestionId). AI 작업이면 [발주 추천 받기]처럼 번호를 기기에 남긴다 */
export function useRegenerateSuggestion() {
  const scope = useScope()
  const refresh = useRefresh(scope)
  const rememberJob = useAiJobNoticeStore((state) => state.rememberJob)
  return useMutation({
    mutationFn: (suggestionId) => purchaseApi.regenerateSuggestion(scope.storeId, suggestionId),
    onSuccess: (result) => {
      if (result?.jobId) rememberJob(aiJobScope(scope.memberId, scope.storeId), 'PURCHASE', result.jobId)
    },
    onSettled: refresh,
  })
}

/** AI 작업 진행. 끝나면(성공 · 실패) 더 묻지 않는다. 조회 실패(403 · 404 · 네트워크)도 멈춘다 */
export function useSuggestionJob(jobId) {
  const scope = useScope()
  return useQuery({
    queryKey: [...scope.root, 'job', String(jobId)],
    queryFn: ({ signal }) => purchaseApi.getAgentJob(scope.storeId, jobId, { signal }),
    enabled: scope.ready && Boolean(jobId),
    refetchOnWindowFocus: false,
    refetchInterval: pollAgentJob((job) => jobView(job).state !== 'running'),
  })
}

/** 묶음 승인: 여러 AI 작업을 한 번에 (같은 키라 품목 하나의 찾는 중 화면과 캐시를 나눈다). jobId → { data, isError } */
export function useSuggestionJobs(jobIds) {
  const scope = useScope()
  const results = useQueries({
    queries: jobIds.map((jobId) => ({
      queryKey: [...scope.root, 'job', String(jobId)],
      queryFn: ({ signal }) => purchaseApi.getAgentJob(scope.storeId, jobId, { signal }),
      enabled: scope.ready,
      refetchOnWindowFocus: false,
      refetchInterval: pollAgentJob((job) => jobView(job).state !== 'running'),
    })),
  })
  return new Map(jobIds.map((jobId, i) => [jobId, { data: results[i].data, isError: results[i].isError }]))
}

/** 묶음 승인: 만든 제안을 번호로 여러 개 (결정 전 목록에서 빠진 제안이 끝났는지 본다). suggestionId → { data, isError } */
export function usePurchaseSuggestionsById(suggestionIds) {
  const scope = useScope()
  const results = useQueries({
    queries: suggestionIds.map((suggestionId) => ({
      queryKey: [...scope.root, 'suggestion', String(suggestionId)],
      queryFn: ({ signal }) => purchaseApi.getSuggestion(scope.storeId, suggestionId, { signal }),
      enabled: scope.ready,
    })),
  })
  return new Map(suggestionIds.map((suggestionId, i) => [suggestionId, { data: results[i].data, isError: results[i].isError }]))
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

const NO_OPEN = new Map()

/** 열린 발주 추천을 품목 번호로 (#584 재고 화면 '추천 대기 중' · [추천 보기]). 못 읽었으면 빈 표 (그때는 [발주 추천 받기]가 서버에서 열린 추천을 찾아 준다) */
export function useOpenSuggestionByItem() {
  const open = useOpenPurchaseSuggestions()
  return open.isSuccess ? openSuggestionByItem(open.data) : NO_OPEN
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

/** 단골 가게 주문 결과 입력 (#423). 응답 = 발주 상세 */
export function useRecordManualResult() {
  const scope = useScope()
  const refresh = useRefresh(scope)
  return useMutation({
    mutationFn: ({ purchaseOrderId, ...body }) => purchaseApi.recordManualResult(scope.storeId, purchaseOrderId, body),
    onSettled: refresh,
  })
}

/** 후보의 쇼핑몰 이름을 찾을 재료: 이 매장 거래처 + 제휴 쇼핑몰 목록. 못 읽어도 화면은 번호로 보여 준다 */
export function useCandidateNames() {
  const suppliers = useSuppliers()
  const malls = useMallConnections()
  return { suppliers: suppliers.data ?? [], malls: malls.data ?? [] }
}

// ---- 쇼핑몰 주문서 · 결제 확인 (#408) ----

const POLLING_STATES = ['CREATING', 'CHECKING_PAYMENT']

/** [주문서 만들기]. 응답 = 발주 상세 (checkout.state). 쇼핑몰 미연결은 409 code MALL_AUTH_REQUIRED
 *   만드는 중이면 발주 번호를 기기에 남겨 화면을 떠나도 다 만들면 AI 도우미가 알린다 (AiJobAlerts) */
export function useCreateCheckout() {
  const scope = useScope()
  const refresh = useRefresh(scope)
  const rememberJob = useAiJobNoticeStore((state) => state.rememberJob)
  return useMutation({
    mutationFn: (purchaseOrderId) => purchaseApi.createCheckout(scope.storeId, purchaseOrderId),
    onSuccess: (order, purchaseOrderId) => {
      if (order?.checkout?.state === 'CREATING') rememberJob(aiJobScope(scope.memberId, scope.storeId), 'CHECKOUT', order.id ?? purchaseOrderId)
    },
    onSettled: refresh,
  })
}

/** 결제 확인 요청 (돌아오기 화면 · [결제 확인]). 응답 = 발주 상세 */
export function useCheckPayment() {
  const scope = useScope()
  const refresh = useRefresh(scope)
  return useMutation({ mutationFn: (checkoutId) => purchaseApi.checkPayment(scope.storeId, checkoutId), onSettled: refresh })
}

/** 입고 확정. 재고 · 입고 예정 · 발주 상태가 바뀌므로 발주 · 재고 쿼리를 다시 읽는다 */
export function useConfirmReceipt() {
  const scope = useScope()
  const refresh = useRefresh(scope)
  return useMutation({
    mutationFn: ({ purchaseOrderId, lines, key }) => purchaseApi.confirmReceipt(scope.storeId, purchaseOrderId, lines, key),
    onSettled: refresh,
  })
}

/** 안 온 수량 정리 { purchaseOrderId, lineId, reason }. 정리한 수량은 입고 예정에서 빠져 발주 필요량에 다시 잡힌다 */
export function useCloseLine() {
  const scope = useScope()
  const refresh = useRefresh(scope)
  return useMutation({
    mutationFn: ({ purchaseOrderId, lineId, reason }) => purchaseApi.closeLine(scope.storeId, purchaseOrderId, lineId, reason),
    onSettled: refresh,
  })
}

/** 발주 취소 (기록에서만). 입고 예정에서 빠진다 */
export function useCancelOrder() {
  const scope = useScope()
  const refresh = useRefresh(scope)
  return useMutation({ mutationFn: (purchaseOrderId) => purchaseApi.cancelOrder(scope.storeId, purchaseOrderId), onSettled: refresh })
}

/** 결제만 남은 주문서 목록 */
export function useAwaitingPayments() {
  const scope = useScope()
  return useQuery({
    queryKey: [...scope.root, 'checkouts'],
    queryFn: ({ signal }) => purchaseApi.getAwaitingPayments(scope.storeId, { signal }),
    enabled: scope.ready,
  })
}

const ORDER_PAGE_SIZE = 100
const DONE_PAGE_SIZE = 20

/**
 * 발주 현황 (26-0) 진행 중 · 실패·확인 필요: 끝나지 않은 발주를 서버에서 상태로 걸러 마지막 페이지까지 읽는다
 *   (탭 기준이 상태 + 주문서 · 보내기 · 결제 상태라 서버 상태 필터만으로 탭을 나눌 수 없어, 끝나지 않은 발주는 모두 받아 화면에서 나눈다)
 */
export function useActivePurchaseOrders() {
  const scope = useScope()
  return useQuery({
    queryKey: [...scope.root, 'orders', 'active'],
    queryFn: async ({ signal }) => {
      const rows = []
      for (let page = 0; ; page += 1) {
        const data = await purchaseApi.getOrders(scope.storeId, { statuses: ACTIVE_ORDER_STATUSES, page, size: ORDER_PAGE_SIZE }, { signal })
        rows.push(...(data?.content ?? []))
        if (data?.last !== false) return rows
      }
    },
    select: (rows) => rows.filter(isListedOrder).map(orderView),
    enabled: scope.ready,
  })
}

/** 발주 현황 완료 탭: 서버에서 끝난 상태로 걸러 20건씩 ([더 보기]). total = 전체 건수 */
export function useDonePurchaseOrders() {
  const scope = useScope()
  return useInfiniteQuery({
    queryKey: [...scope.root, 'orders', 'done'],
    queryFn: ({ pageParam, signal }) =>
      purchaseApi.getOrders(scope.storeId, { statuses: DONE_ORDER_STATUSES, page: pageParam, size: DONE_PAGE_SIZE }, { signal }),
    initialPageParam: 0,
    getNextPageParam: (last) => (last?.last === false ? last.number + 1 : undefined),
    select: (data) => ({
      orders: data.pages.flatMap((page) => page?.content ?? []).map(orderView),
      total: data.pages[0]?.totalElements ?? 0,
    }),
    enabled: scope.ready,
  })
}

/** 발주 상세. 주문서를 만드는 중 · 결제 확인 중이면 2초마다 다시 읽는다 (조회 실패면 멈춘다) */
export function usePurchaseOrder(purchaseOrderId) {
  const scope = useScope()
  return useQuery({
    queryKey: [...scope.root, 'order', String(purchaseOrderId)],
    queryFn: ({ signal }) => purchaseApi.getOrder(scope.storeId, purchaseOrderId, { signal }),
    enabled: scope.ready && Boolean(purchaseOrderId),
    refetchOnWindowFocus: false,
    refetchInterval: (query) =>
      query.state.status !== 'error' && POLLING_STATES.includes(query.state.data?.checkout?.state) ? 2000 : false,
  })
}
