import { useMutation, useQueries, useQuery, useQueryClient } from '@tanstack/react-query'
import { inventoryApi } from '@/api/inventory'
import { purchaseApi } from '@/api/purchase'
import { useAuthStore } from '@/store/useAuthStore'
import { useStoreSelection } from '@/store/useStoreSelection'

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

/** 재고 현황 목록. statuses 는 탭 조건 (비면 전체). 사용 중 품목만이 기본. enabled = false 면 읽지 않는다 (헤더 알림이 주간 정비 알림이 있을 때만) */
export function useStockSummaries({ name = '', statuses = [], active = true, enabled = true } = {}) {
  const scope = useInventoryScope()
  return useQuery({
    queryKey: [...scope.root, 'stocks', { name: name.trim(), statuses: [...statuses].sort(), active }],
    queryFn: ({ signal }) => inventoryApi.getStockSummaries(scope.storeId, { name, statuses, active, size: STOCK_PAGE_SIZE }, { signal }),
    enabled: scope.ready && enabled,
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

/** 품목 구매 설정 (#189): 주 거래처(이름 · 주문 방식 · 연락처) + purchaseConfig */
export function usePurchaseSetting(itemId) {
  const scope = useInventoryScope()
  return useQuery({
    queryKey: [...scope.root, 'purchase-setting', Number(itemId)],
    queryFn: ({ signal }) => inventoryApi.getPurchaseSetting(scope.storeId, itemId, { signal }),
    enabled: scope.ready && Boolean(itemId),
  })
}

/** 품목 부족 기준 설정 (#327): mode · bufferDays · manualReorderPoint · autoReorderPoint · reorderPoint · policy */
export function useReorderSetting(itemId, { enabled = true } = {}) {
  const scope = useInventoryScope()
  return useQuery({
    queryKey: [...scope.root, 'reorder-setting', Number(itemId)],
    queryFn: ({ signal }) => inventoryApi.getReorderSetting(scope.storeId, itemId, { signal }),
    enabled: scope.ready && Boolean(itemId) && enabled,
  })
}

/** 부족 기준 저장. vars: { itemId, mode, bufferDays, manualReorderPoint }. 성공하면 재고 쿼리와 홈(부족 카드)을 다시 읽는다 */
export function useSaveReorderSetting() {
  const scope = useInventoryScope()
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: ({ itemId, ...body }) => inventoryApi.updateReorderSetting(scope.storeId, itemId, body),
    onSuccess: () => Promise.all([
      queryClient.invalidateQueries({ queryKey: scope.root }),
      queryClient.invalidateQueries({ queryKey: ['home'] }),
    ]),
  })
}

/** 이 매장 거래처 (이름 순). 품목의 공급처 고르기에 쓴다 — 한 매장 거래처는 한 페이지 안에 든다고 본다 */
export const SUPPLIER_PAGE_SIZE = 100
export function useSuppliers() {
  const scope = useInventoryScope()
  return useQuery({
    queryKey: [...scope.root, 'suppliers'],
    queryFn: ({ signal }) => purchaseApi.getSuppliers(scope.storeId, { size: SUPPLIER_PAGE_SIZE }, { signal }),
    enabled: scope.ready,
    select: (page) => page?.content ?? [],
  })
}

/** 품목 한 건의 발주 필요량 줄 (발주 신청 시트의 단골 가게 안내). 한 품목 API 가 없어서 필요 목록에서 꺼낸다. 목록에 없으면 data 가 null */
export function usePurchaseNeed(itemId, { enabled = true } = {}) {
  const scope = useInventoryScope()
  return useQuery({
    queryKey: [...scope.root, 'purchase-needs'],
    queryFn: ({ signal }) => purchaseApi.getNeeds(scope.storeId, { signal }),
    enabled: scope.ready && Boolean(itemId) && enabled,
    staleTime: 30000,
    select: (list) => list?.find((row) => row.itemId === Number(itemId)) ?? null,
  })
}

/** 발주 필요량 목록 전체 (AI 발주 추천 팝업). 품목 한 건 훅(usePurchaseNeed)과 캐시를 나눠 쓴다 */
export function usePurchaseNeeds({ enabled = true } = {}) {
  const scope = useInventoryScope()
  return useQuery({
    queryKey: [...scope.root, 'purchase-needs'],
    queryFn: ({ signal }) => purchaseApi.getNeeds(scope.storeId, { signal }),
    enabled: scope.ready && enabled,
    staleTime: 30000,
  })
}

/** 여러 품목 상세 (단가 · 포장). useInventoryItem 과 같은 키라 캐시를 나눠 쓴다. 결과는 { [itemId]: query } */
export function useInventoryItemsById(itemIds, { enabled = true } = {}) {
  const scope = useInventoryScope()
  const results = useQueries({
    queries: itemIds.map((itemId) => ({
      queryKey: [...scope.root, 'item', Number(itemId)],
      queryFn: ({ signal }) => inventoryApi.getItem(scope.storeId, itemId, { signal }),
      enabled: scope.ready && enabled,
    })),
  })
  return Object.fromEntries(itemIds.map((itemId, i) => [itemId, results[i]]))
}

export const useCreateSupplier = () => useInventoryServerMutation((storeId, body) => purchaseApi.createSupplier(storeId, body))
export const useUpdateSupplier = () =>
  useInventoryServerMutation((storeId, { supplierId, body }) => purchaseApi.updateSupplier(storeId, supplierId, body))

/**
 * 품목 저장 → (공급처를 보냈으면) 구매 설정 저장. 둘은 따로 요청이라 품목만 저장되고 공급처가 실패할 수 있다:
 * 그때는 오류를 던지지 않고 { item, supplierError } 로 돌려준다 (화면이 품목을 다시 만들지 않게 새 번호로 이어 간다).
 * supplier: { supplierId } 이미 있는 거래처 | { shopName } 쇼핑몰 (없으면 BROWSER 거래처로 만든다) | { supplierId: null } 주 거래처 없음
 *   | { mall: { mallKey, name } } 제휴 쇼핑몰 ("쇼핑몰에서 찾아보기"로 고른 상품. 그 mallKey 거래처, 없으면 만든다)
 *   + leadTimeDays (선택): 그 거래처의 배송 기간을 이 값으로 바꾼다 (null = 모름). 거래처 값이라 같은 거래처의 다른 품목에도 적용된다.
 *     구매 설정보다 먼저 저장해서, 서버가 주 거래처 저장 직후 다시 계산하는 운영 기준이 새 배송 기간을 쓴다 (#118 보완)
 */
export function useSaveInventoryItem() {
  const scope = useInventoryScope()
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: async ({ itemId, itemBody, supplier, purchaseConfig }) => {
      const storeId = scope.storeId
      const item = itemId ? await inventoryApi.updateItem(storeId, itemId, itemBody) : await inventoryApi.createItem(storeId, itemBody)
      if (!supplier) return { item }
      try {
        const target = supplier.mall
          ? await mallSupplier(storeId, supplier.mall, supplier.leadTimeDays)
          : supplier.shopName ? await shopSupplier(storeId, supplier.shopName, supplier.leadTimeDays) : supplier.current ?? null
        const defaultSupplierId = supplier.mall || supplier.shopName ? target.id : supplier.supplierId
        if (target && supplier.leadTimeDays !== undefined && (target.leadTimeDays ?? null) !== supplier.leadTimeDays) {
          // 수정은 통째로 바꾸므로 제휴 쇼핑몰 키(mallKey)도 그대로 보낸다 (빠뜨리면 지워진다)
          const { name, orderChannel, contact, mallKey } = target
          await purchaseApi.updateSupplier(storeId, target.id, { name, orderChannel, contact, leadTimeDays: supplier.leadTimeDays, mallKey: mallKey ?? null })
        }
        await inventoryApi.updatePurchaseSetting(storeId, item.id, { defaultSupplierId, purchaseConfig })
        return { item }
      } catch (supplierError) {
        return { item, supplierError }
      }
    },
    onSettled: () => queryClient.invalidateQueries({ queryKey: scope.root }),
  })
}

/**
 * 제휴 쇼핑몰 거래처. 그 mallKey 거래처가 있으면 그 거래처, 없으면 쇼핑몰 이름 · BROWSER · mallKey 로 만든다 (배송 기간을 함께).
 * 찾기는 서버 목록의 mallKey 조건으로 한다 (거래처가 많아도 한 번에). 동시에 만들어져 409 면 다시 찾는다.
 * 다시 찾아도 없으면 mallKey 없는 같은 이름 거래처 때문이라, 사장님이 알아들을 수 있게 안내한다
 */
async function mallSupplier(storeId, { mallKey, name }, leadTimeDays) {
  const find = async () => {
    const page = await purchaseApi.getSuppliers(storeId, { mallKey, size: 1 })
    return page?.content?.find((s) => s.mallKey === mallKey) ?? null
  }
  const found = await find()
  if (found) return found
  try {
    return await purchaseApi.createSupplier(storeId, { name, orderChannel: 'BROWSER', mallKey, leadTimeDays: leadTimeDays ?? null })
  } catch (err) {
    if (err?.status !== 409) throw err
    const again = await find()
    if (again) return again
    throw new Error(`이미 '${name}' 이름의 다른 거래처가 있어 쇼핑몰 거래처로 연결하지 못했어요. 오프라인 탭에서 그 거래처를 고르거나 다른 쇼핑몰을 골라 주세요.`, { cause: err })
  }
}

/**
 * 쇼핑몰 거래처. 같은 이름이 있으면 그 거래처, 없으면 쇼핑몰(BROWSER)로 만든다 (배송 기간을 함께). 동시에 만들어져 409 면 다시 찾는다
 */
async function shopSupplier(storeId, shopName, leadTimeDays) {
  const find = async () => {
    const page = await purchaseApi.getSuppliers(storeId, { name: shopName, size: SUPPLIER_PAGE_SIZE })
    return page?.content?.find((s) => s.name === shopName) ?? null
  }
  const found = await find()
  if (found) return found
  try {
    return await purchaseApi.createSupplier(storeId, { name: shopName, orderChannel: 'BROWSER', leadTimeDays: leadTimeDays ?? null })
  } catch (err) {
    const again = err?.status === 409 ? await find() : null
    if (again) return again
    throw err
  }
}

export const useDeactivateInventoryItem = () => useInventoryServerMutation((storeId, itemId) => inventoryApi.deactivateItem(storeId, itemId))
export const useSetInitialStock = () =>
  useInventoryServerMutation((storeId, { itemId, ...body }) => inventoryApi.setInitialStock(storeId, itemId, body))
export const useRecordStockCount = () =>
  useInventoryServerMutation((storeId, { itemId, ...body }) => inventoryApi.recordStockCount(storeId, itemId, body))
/** vars: { itemId, type, qty, occurredAt, memo, idempotencyKey } — 키는 화면이 저장을 누를 때 만든다 */
export const useRecordStockAdjustment = () =>
  useInventoryServerMutation((storeId, { itemId, ...body }) => inventoryApi.recordStockAdjustment(storeId, itemId, body))
