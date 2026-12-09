import { storePath } from './store-path.js'

/**
 * 품목 · 재고의 HTTP 계약 (UF-09 ~ 11, 구현-3-1 · 3-2 · 3-4 · 3-6). 서버: InventoryItemController · InventoryStockController.
 * 수량은 모두 관리 단위(unit: G · ML · EA)다. 구매 단위 → 관리 단위 환산은 화면이 입력하는 순간 한다 (frontend.md 재고 수량 입력).
 * 오류는 서버 { code, message } 를 그대로 넘긴다 (client.js 가 err.message · err.status · err.code 로 만든다).
 */
export function createInventoryApi(request) {
  const store = storePath
  const items = (storeId) => `${store(storeId)}/inventory-items`
  const item = (storeId, itemId) => `${items(storeId)}/${encodeURIComponent(itemId)}`
  const json = (method, body, headers) => ({ method, body: JSON.stringify(body), ...(headers ? { headers } : {}) })
  // 값이 없는 조건은 보내지 않는다. 배열은 같은 이름을 여러 번 (?status=A&status=B)
  const query = (params) => {
    const search = new URLSearchParams()
    for (const [key, value] of Object.entries(params)) {
      if (value === undefined || value === null || value === '') continue
      for (const one of Array.isArray(value) ? value : [value]) search.append(key, String(one))
    }
    const text = search.toString()
    return text ? `?${text}` : ''
  }

  return {
    // 품목
    getItems: (storeId, { name, active, page, size, sort } = {}, { signal } = {}) =>
      request(`${items(storeId)}${query({ name: name?.trim(), active, page, size, sort })}`, { signal }),
    getItem: (storeId, itemId, { signal } = {}) => request(item(storeId, itemId), { signal }),
    createItem: (storeId, body) => request(items(storeId), json('POST', body)),
    /** 관리 단위(unit)는 바꿀 수 없다. 비운 칸은 지워지고, packPrice 를 빼면 단가는 그대로다 */
    updateItem: (storeId, itemId, body) => request(item(storeId, itemId), json('PUT', body)),
    deactivateItem: (storeId, itemId) => request(`${item(storeId, itemId)}/deactivate`, { method: 'PATCH' }),
    /** 사용 중지 되돌리기. 같은 이름의 사용 중 품목이 있으면 409 */
    reactivateItem: (storeId, itemId) => request(`${item(storeId, itemId)}/reactivate`, { method: 'PATCH' }),

    // 구매 설정 (#189): 주 거래처 + purchaseConfig. 거래처 칸(이름 · 주문 방식 · 연락처 · 배송 기간)은 서버가 붙여 준다
    getPurchaseSetting: (storeId, itemId, { signal } = {}) => request(`${item(storeId, itemId)}/purchase-setting`, { signal }),
    /** 통째로 바꾼다: 빠진 칸은 지워진다. 그래서 화면은 읽은 purchaseConfig 에 바꾼 칸만 덮어써서 보낸다 */
    updatePurchaseSetting: (storeId, itemId, { defaultSupplierId = null, purchaseConfig = null }) =>
      request(`${item(storeId, itemId)}/purchase-setting`, json('PUT', { defaultSupplierId, purchaseConfig })),

    // 부족 기준(발주 검토 기준) 설정 (#327): 자동 / 직접 지정 · 여유 일수 · 자동 기준과 근거
    getReorderSetting: (storeId, itemId, { signal } = {}) => request(`${item(storeId, itemId)}/reorder-setting`, { signal }),
    /** 통째로 바꾼다: 빠진 칸은 지워진다. manualReorderPoint(MANUAL 일 때만) · expectedDailyUse 는 관리 단위 */
    // orderCycleDays(주문 주기 1 ~ 7일)는 보낼 때만 넣는다. 빼면 서버가 지금 값을 그대로 둔다
    updateReorderSetting: (storeId, itemId, { mode, bufferDays, manualReorderPoint = null, expectedDailyUse = null, orderCycleDays }) =>
      request(`${item(storeId, itemId)}/reorder-setting`,
        json('PUT', { mode, bufferDays, manualReorderPoint, expectedDailyUse, ...(orderCycleDays === undefined ? {} : { orderCycleDays }) })),

    // 재고 현황 · 기록
    /** 품목별 추정 재고 · 상태. 서버가 이름 순으로 준다 (sort 는 쓰지 않는다). statuses 가 비면 상태와 관계없이 전체 */
    getStockSummaries: (storeId, { name, active, statuses, page, size } = {}, { signal } = {}) =>
      request(`${items(storeId)}/stocks${query({ name: name?.trim(), active, status: statuses, page, size })}`, { signal }),
    /** 추정 재고. at(ISO 문자열)을 주면 그 시각 기준 (실사 · 폐기 저장 전 미리보기) */
    getStockAt: (storeId, itemId, { at } = {}, { signal } = {}) =>
      request(`${item(storeId, itemId)}/stock${query({ at })}`, { signal }),
    getStockCounts: (storeId, itemId, { page, size } = {}, { signal } = {}) =>
      request(`${item(storeId, itemId)}/stock-counts${query({ page, size })}`, { signal }),
    getTransactions: (storeId, itemId, { page, size } = {}, { signal } = {}) =>
      request(`${item(storeId, itemId)}/transactions${query({ page, size })}`, { signal }),

    // 저장 (수량은 관리 단위)
    /** 품목당 한 번. 이미 있으면 409 → 실사로 고친다 */
    setInitialStock: (storeId, itemId, { countedQty, countedAt, memo = null }) =>
      request(`${item(storeId, itemId)}/initial-stock`, json('POST', { countedQty, countedAt, memo })),
    recordStockCount: (storeId, itemId, { countedQty, countedAt, memo = null }) =>
      request(`${item(storeId, itemId)}/stock-counts`, json('POST', { countedQty, countedAt, memo })),
    /** 폐기(DISPOSAL) · 손실(LOSS). idempotencyKey 는 저장을 누를 때 한 번 만들고 재전송에는 같은 키를 쓴다 */
    recordStockAdjustment: (storeId, itemId, { type, qty, occurredAt, memo = null, idempotencyKey }) => {
      if (!idempotencyKey) throw new Error('중복 저장 방지 키가 없어요.')
      return request(`${item(storeId, itemId)}/stock-adjustments`,
        json('POST', { type, qty, occurredAt, memo }, { 'Idempotency-Key': idempotencyKey }))
    },
  }
}
