import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { adjustInventoryItem, getInventory, inventoryApi, saveInventoryItem } from '@/api/inventory'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'
import * as mock from './mock'

// ---- 서버 재고 API (#178) ----
// 캐시는 회원 · 세션 · 매장으로 나눈다. 다른 매장 · 이전 로그인의 자료를 보여 주지 않는다.
// 수량 · 상태는 서버 계산을 그대로 쓴다. 저장하면 이 매장의 재고 쿼리를 모두 다시 읽는다 (목록 · 상세 · 이력 숫자가 함께 바뀐다).

/** 한 매장 품목은 한 페이지 안에 든다고 본다 (#178 정할 것 9). 상태 순 정렬을 화면에서 하려면 전부 필요하다 */
export const STOCK_PAGE_SIZE = 200
// 품목 상세의 이력 한 쪽 크기 (휴대폰 한두 화면 안에 들게)
export const COUNT_PAGE_SIZE = 5
export const HISTORY_PAGE_SIZE = 10

function useInventoryScope() {
  const memberId = useAuthStore((state) => state.user?.memberId)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const storeId = useStoreSelection((state) => state.storeId)
  return { memberId, epoch, storeId, ready: Boolean(memberId && storeId), root: ['inventory-server', memberId, epoch, storeId] }
}

/** 재고 현황 목록. statuses 는 탭 조건 (비면 전체). 사용 중 품목만이 기본 */
export function useStockSummaries({ name = '', statuses = [], active = true } = {}) {
  const scope = useInventoryScope()
  return useQuery({
    queryKey: [...scope.root, 'stocks', { name: name.trim(), statuses: [...statuses].sort(), active }],
    queryFn: ({ signal }) => inventoryApi.getStockSummaries(scope.storeId, { name, statuses, active, size: STOCK_PAGE_SIZE }, { signal }),
    enabled: scope.ready,
    staleTime: 30000,
  })
}

/** 품목 한 건 (단가 · 포장 · 사용 여부) */
export function useInventoryItem(itemId) {
  const scope = useInventoryScope()
  return useQuery({
    queryKey: [...scope.root, 'item', Number(itemId)],
    queryFn: ({ signal }) => inventoryApi.getItem(scope.storeId, itemId, { signal }),
    enabled: scope.ready && Boolean(itemId),
  })
}

/**
 * 품목 한 건의 재고 요약 (#178 정할 것 8): 한 품목 요약 API 가 없어서 재고 현황 목록에서 그 품목 줄을 꺼낸다.
 * 사용 중지 품목도 찾을 수 있게 active 조건 없이 읽는다. 없으면 data 가 null
 */
export function useStockSummary(itemId) {
  const scope = useInventoryScope()
  return useQuery({
    queryKey: [...scope.root, 'stocks', { name: '', statuses: [], active: null }],
    queryFn: ({ signal }) => inventoryApi.getStockSummaries(scope.storeId, { size: STOCK_PAGE_SIZE }, { signal }),
    enabled: scope.ready && Boolean(itemId),
    staleTime: 30000,
    select: (page) => page?.content?.find((row) => row.itemId === Number(itemId)) ?? null,
  })
}

/** 특정 시각 추정 재고 (실사 · 폐기 미리보기). at 은 ISO 문자열, 없으면 지금 */
export function useStockAt(itemId, at, { enabled = true } = {}) {
  const scope = useInventoryScope()
  return useQuery({
    queryKey: [...scope.root, 'stock-at', Number(itemId), at ?? null],
    queryFn: ({ signal }) => inventoryApi.getStockAt(scope.storeId, itemId, { at }, { signal }),
    enabled: scope.ready && Boolean(itemId) && enabled,
  })
}

export function useStockCounts(itemId, page = 0) {
  const scope = useInventoryScope()
  return useQuery({
    queryKey: [...scope.root, 'stock-counts', Number(itemId), page],
    queryFn: ({ signal }) => inventoryApi.getStockCounts(scope.storeId, itemId, { page, size: COUNT_PAGE_SIZE }, { signal }),
    enabled: scope.ready && Boolean(itemId),
    placeholderData: (previous) => previous,
  })
}

export function useItemTransactions(itemId, page = 0) {
  const scope = useInventoryScope()
  return useQuery({
    queryKey: [...scope.root, 'transactions', Number(itemId), page],
    queryFn: ({ signal }) => inventoryApi.getTransactions(scope.storeId, itemId, { page, size: HISTORY_PAGE_SIZE }, { signal }),
    enabled: scope.ready && Boolean(itemId),
    placeholderData: (previous) => previous,
  })
}

// 저장은 요청을 보낸 매장으로 고정하고, 성공하면 그 매장의 재고 쿼리를 모두 다시 읽는다
function useInventoryServerMutation(fn) {
  const scope = useInventoryScope()
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (vars) => fn(scope.storeId, vars),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: scope.root }),
  })
}

export const useCreateInventoryItem = () => useInventoryServerMutation((storeId, body) => inventoryApi.createItem(storeId, body))
export const useUpdateInventoryItem = () =>
  useInventoryServerMutation((storeId, { itemId, body }) => inventoryApi.updateItem(storeId, itemId, body))
export const useDeactivateInventoryItem = () => useInventoryServerMutation((storeId, itemId) => inventoryApi.deactivateItem(storeId, itemId))
export const useSetInitialStock = () =>
  useInventoryServerMutation((storeId, { itemId, ...body }) => inventoryApi.setInitialStock(storeId, itemId, body))
export const useRecordStockCount = () =>
  useInventoryServerMutation((storeId, { itemId, ...body }) => inventoryApi.recordStockCount(storeId, itemId, body))
/** vars: { itemId, type, qty, occurredAt, memo, idempotencyKey } — 키는 화면이 저장을 누를 때 만든다 */
export const useRecordStockAdjustment = () =>
  useInventoryServerMutation((storeId, { itemId, ...body }) => inventoryApi.recordStockAdjustment(storeId, itemId, body))

// ---- 목업 (화면을 서버로 옮기면 지운다. 발주 추천 목업 OrderRecommendationPage 도 useInventory 를 쓴다) ----

// queryKey 에 storeId 를 넣어 매장별로 캐시를 나눈다 (useStoreSelection 주석 참고)
// 처음 그릴 때는 목업 원본을 보여 주고(initialData), 곧바로 api 값으로 다시 맞춘다(initialDataUpdatedAt: 0)
// 품목 이름 수정 등이 화면 사이에 유지되도록 목업 API(api/inventory.js)를 거친다
export const useInventory = () => {
  const storeId = useStoreSelection((s) => s.storeId)
  return useQuery({ queryKey: ['inventory', 'inventory', storeId], queryFn: () => getInventory(storeId), initialData: mock.inventory, initialDataUpdatedAt: 0 })
}

// 저장 · 입고 · 실사 모두 끝나면 재고 목록을 다시 불러온다
const useInventoryMutation = (fn) => {
  const storeId = useStoreSelection((s) => s.storeId)
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (vars) => fn(storeId, vars),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['inventory', 'inventory', storeId] }),
  })
}

export const useSaveInventoryItem = () => useInventoryMutation((storeId, { id, patch }) => saveInventoryItem(storeId, id, patch))

// 입고 반영은 features/purchase/queries 의 useConfirmDelivery 로만 한다 (같은 입고 중복 반영 방지)

export const useAdjustInventoryItem = () =>
  useInventoryMutation((storeId, { id, counted, countedAt }) => adjustInventoryItem(storeId, id, counted, countedAt))
