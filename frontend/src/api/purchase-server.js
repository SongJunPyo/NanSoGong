import { storePath } from './store-path.js'
import { createAgentApi } from './agent-server.js'

/**
 * 거래처의 HTTP 계약 (#189). 서버: PurchaseSupplierController (`/api/stores/{storeId}/suppliers`).
 * 주문 방식(orderChannel): MANUAL 사장님 직접 주문(단골 가게) · BROWSER 쇼핑몰 · API 연동 거래처.
 * 같은 매장에서 같은 이름은 409. 오류는 서버 { code, message } 를 그대로 넘긴다.
 */
export function createPurchaseApi(request) {
  const agentApi = createAgentApi(request)
  const suppliers = (storeId) => `${storePath(storeId)}/suppliers`
  const store = storePath
  const orders = (storeId) => `${store(storeId)}/purchase-orders`
  const json = (method, body) => ({ method, body: JSON.stringify(body) })

  return {
    /** 이름 순 한 페이지. name 은 이름 일부 (대소문자 무시) */
    getSuppliers: (storeId, { name, mallKey, page, size } = {}, { signal } = {}) => {
      const search = new URLSearchParams()
      if (name?.trim()) search.set('name', name.trim())
      if (mallKey?.trim()) search.set('mallKey', mallKey.trim()) // 그 제휴 쇼핑몰 거래처만 (0 · 1건)
      if (page !== undefined) search.set('page', String(page))
      if (size !== undefined) search.set('size', String(size))
      const text = search.toString()
      return request(`${suppliers(storeId)}${text ? `?${text}` : ''}`, { signal })
    },
    createSupplier: (storeId, { name, orderChannel, contact = null, leadTimeDays = null, mallKey = null }) =>
      request(suppliers(storeId), json('POST', { name, orderChannel, contact, leadTimeDays, mallKey })),
    /**
     * 발주 필요 품목 (#222, PurchaseOrderController `GET …/purchase-orders/needs`). 저장하지 않고 요청 때 계산한다.
     * 줄: { itemId, purchaseUnit, packSize, needQty, orderQty(구매 단위 정수 · 계산 못 하면 null), supplierId, supplierName, orderChannel, reasons, … }
     */
    getNeeds: (storeId, { signal } = {}) => request(`${store(storeId)}/purchase-orders/needs`, { signal }),
    /**
     * 발주 신청 (#463, PurchaseSuggestController `POST …/purchase-orders/suggestion-jobs`). 품목마다 AI 제안 작업 하나.
     * 단골 가게(#423)는 AI 작업 없이 바로 제안을 만들어 started 에 suggestionId 를 준다 (job = null).
     * 응답 { started[{ itemId, itemName, created, job, suggestionId }], skipped[{ itemId, itemName, reason, needReasons }] }
     *   열린 제안이 있으면 started 에 suggestionId (job = null), 작업 중이거나 새로 시작하면 job
     */
    startSuggestion: (storeId, itemIds) => request(`${orders(storeId)}/suggestion-jobs`, json('POST', { itemIds })),
    /** AI 작업 진행 (공통 `GET …/agent/jobs/{jobId}`). 끝나면 suggestionId */
    getAgentJob: agentApi.getJob,
    /** 발주 제안 한 버전 (공통 `GET …/agent/suggestions/{id}`). payload { itemId, designated, candidates[] } */
    getSuggestion: agentApi.getSuggestion,
    /**
     * 단골 가게 대안 탐색 (#423, `POST …/purchase-orders/suggestions/{id}/alternative-jobs`). 202 + AI 작업 { jobId, … }.
     * 찾으면 제휴몰 후보 + 단골 가게 줄로 새 버전이 생긴다. 단골 가게 제안이 아니거나 작업 중 · 지난 버전이면 409
     */
    searchAlternatives: (storeId, suggestionId) =>
      request(`${orders(storeId)}/suggestions/${encodeURIComponent(suggestionId)}/alternative-jobs`, { method: 'POST' }),
    /** 결정 전 발주 제안 목록 (검토 대기 · 보류) */
    getOpenSuggestions: (storeId, { signal } = {}) =>
      agentApi.getSuggestions(storeId, 'type=PURCHASE&status=PENDING&status=ON_HOLD&page=0&size=50', { signal }),
    /** 수량 고치기: 남길 후보와 수량 + 이유(RECIPE_USAGE · STOCK_SITUATION · SUPPLIER · OTHER, OTHER 면 reasonText) → 새 버전 */
    editSuggestion: (storeId, suggestionId, { candidates, reason, reasonText = null }) =>
      request(`${orders(storeId)}/suggestions/${encodeURIComponent(suggestionId)}/edits`, json('POST', { candidates, reason, reasonText })),
    /**
     * 다시 추천받기 (`POST …/purchase-orders/suggestions/{id}/regenerations`). 같은 품목 · 주 거래처로 다시 찾아 새 버전을 만든다.
     * 202 AI 작업 { jobId, … } · 단골 가게는 AI 없이 201 새 제안 { suggestionId, … }. 작업 중 · 지난 버전 · 결정한 제안이면 409
     */
    regenerateSuggestion: (storeId, suggestionId) =>
      request(`${orders(storeId)}/suggestions/${encodeURIComponent(suggestionId)}/regenerations`, { method: 'POST' }),
    /** 승인(candidateId 필수) · 보류 · 반려 */
    decideSuggestion: (storeId, suggestionId, { decision, candidateId = null, reason = null }) =>
      request(`${orders(storeId)}/suggestions/${encodeURIComponent(suggestionId)}/decisions`, json('POST', { decision, reason, candidateId })),
    /**
     * 주문 대기 (#464 · #423). [{ purchaseOrderId, supplierName, mallKey, orderMethod(BROWSER · MANUAL), supplierContact, lines[], itemsAmount, pricedAmount,
     *   shippingFee, maxTotalAmount, expectedArrival }]. 단골 가게는 단가를 모르는 줄이 있으면 itemsAmount · maxTotalAmount 가 null
     */
    getQueues: (storeId, { signal } = {}) => request(`${orders(storeId)}/queues`, { signal }),
    /**
     * 단골 가게 주문 결과 입력 (#423, `POST …/purchase-orders/{id}/manual-result`). 연락해서 실제로 주문한 수량 · 단가 · 배송비.
     * items[{ purchaseOrderItemId, qty, unitPrice }] 는 주문 대기에 남은 줄 전부 (주문 안 함 = qty 0). 응답은 발주 상세 (REQUESTED · 결제 UNKNOWN)
     */
    recordManualResult: (storeId, purchaseOrderId, { items, shippingFee = null, orderedAt = null }) =>
      request(`${orders(storeId)}/${encodeURIComponent(purchaseOrderId)}/manual-result`, json('POST', { items, shippingFee, orderedAt })),
    /** 주문 대기에서 품목 빼기 (#464). 응답은 발주 상세. 마지막 줄을 빼면 발주가 취소된다 */
    removeQueueLine: (storeId, purchaseOrderId, lineId) =>
      request(`${orders(storeId)}/${encodeURIComponent(purchaseOrderId)}/lines/${encodeURIComponent(lineId)}/removal`, { method: 'POST' }),
    /**
     * 쇼핑몰 주문서 만들기 (#408). 201 새로 만듦 · 200 진행 중인 주문서. 응답은 발주 상세 (checkout = 주문서 상태).
     * 쇼핑몰을 연결하지 않았으면 409 code MALL_AUTH_REQUIRED
     */
    createCheckout: (storeId, purchaseOrderId) =>
      request(`${orders(storeId)}/${encodeURIComponent(purchaseOrderId)}/checkouts`, { method: 'POST' }),
    /** 결제 확인 (돌아오기 화면 · [결제 확인]): 쇼핑몰 주문 내역으로 확인을 요청한다. 202 + 발주 상세 */
    checkPayment: (storeId, checkoutId) => request(`${orders(storeId)}/payment-checks`, json('POST', { checkoutId })),
    /** 결제만 남은 주문서 목록 (발주 상세 목록, 결제 확인 전 · 만료 전) */
    getAwaitingPayments: (storeId, { signal } = {}) => request(`${orders(storeId)}/checkouts`, { signal }),
    /** 발주 상세 (checkout · paymentStatus 포함) */
    getOrder: (storeId, purchaseOrderId, { signal } = {}) => request(`${orders(storeId)}/${encodeURIComponent(purchaseOrderId)}`, { signal }),
    /**
     * 입고 확정 (`POST …/purchase-orders/{id}/receipts`). 수량은 구매 단위. 정상 수량만 재고에 더한다.
     * lines[{ purchaseOrderItemId, arrivedQty, normalQty, damagedQty, wrongQty, expiryDate }]
     * key: 같은 key 는 응답을 못 받아 똑같이 다시 보낼 때만 쓴다 (내용이 다르면 409)
     */
    confirmReceipt: (storeId, purchaseOrderId, lines, key) =>
      request(`${orders(storeId)}/${encodeURIComponent(purchaseOrderId)}/receipts`, { ...json('POST', { lines }), headers: { 'Idempotency-Key': key } }),
    /** 안 온 수량 정리 (`POST …/{id}/lines/{lineId}/close`): 그 품목의 남은 수량을 더 받지 않는다. reason 필수 (255자). 응답은 발주 상세 */
    closeLine: (storeId, purchaseOrderId, lineId, reason) =>
      request(`${orders(storeId)}/${encodeURIComponent(purchaseOrderId)}/lines/${encodeURIComponent(lineId)}/close`, json('POST', { reason })),
    /** 발주 취소 (`POST …/{id}/cancel`): 기록에서만 끝낸다 (실제 거래처 주문은 취소하지 않는다). reason 선택 (240자). 응답은 발주 상세 */
    cancelOrder: (storeId, purchaseOrderId, reason = null) =>
      request(`${orders(storeId)}/${encodeURIComponent(purchaseOrderId)}/cancel`, json('POST', { reason })),
    /**
     * 발주 목록 (`GET …/purchase-orders`, 최근 등록순 한 페이지). statuses 를 주면 그 상태만.
     * 응답 Page { content[{ id, supplierName, orderMethod, status, paymentStatus, totalAmount, expectedArrival, … }] }
     */
    getOrders: (storeId, { statuses = [], page = 0, size = 50 } = {}, { signal } = {}) => {
      const search = new URLSearchParams()
      statuses.forEach((status) => search.append('status', status))
      search.set('page', String(page))
      search.set('size', String(size))
      return request(`${orders(storeId)}?${search}`, { signal })
    },
    /** 통째로 바꾼다: 비운 연락처 · 배송 기간은 지워진다 */
    // 수정은 통째로 바꾼다: 제휴 쇼핑몰 거래처는 mallKey 도 함께 보내야 지워지지 않는다
    updateSupplier: (storeId, supplierId, { name, orderChannel, contact = null, leadTimeDays = null, mallKey = null }) =>
      request(`${suppliers(storeId)}/${encodeURIComponent(supplierId)}`, json('PUT', { name, orderChannel, contact, leadTimeDays, mallKey })),
    /** 거래처 삭제 (#567). 응답 없음(204). 발주 기록이 있거나 주 거래처로 둔 품목이 있으면 409 (서버 문구를 그대로 보여 준다) */
    deleteSupplier: (storeId, supplierId) =>
      request(`${suppliers(storeId)}/${encodeURIComponent(supplierId)}`, { method: 'DELETE' }),
  }
}
