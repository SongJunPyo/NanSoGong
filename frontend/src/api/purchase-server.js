/**
 * 거래처의 HTTP 계약 (#189). 서버: PurchaseSupplierController (`/api/stores/{storeId}/suppliers`).
 * 주문 방식(orderChannel): MANUAL 사장님 직접 주문(단골 가게) · BROWSER 쇼핑몰 · API 연동 거래처.
 * 같은 매장에서 같은 이름은 409. 오류는 서버 { code, message } 를 그대로 넘긴다.
 */
export function createPurchaseApi(request) {
  const suppliers = (storeId) => {
    if (!storeId) throw new Error('매장을 먼저 선택해 주세요.')
    return `/stores/${encodeURIComponent(storeId)}/suppliers`
  }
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
    getNeeds: (storeId, { signal } = {}) => {
      if (!storeId) throw new Error('매장을 먼저 선택해 주세요.')
      return request(`/stores/${encodeURIComponent(storeId)}/purchase-orders/needs`, { signal })
    },
    /** 통째로 바꾼다: 비운 연락처 · 배송 기간은 지워진다 */
    // 수정은 통째로 바꾼다: 제휴 쇼핑몰 거래처는 mallKey 도 함께 보내야 지워지지 않는다
    updateSupplier: (storeId, supplierId, { name, orderChannel, contact = null, leadTimeDays = null, mallKey = null }) =>
      request(`${suppliers(storeId)}/${encodeURIComponent(supplierId)}`, json('PUT', { name, orderChannel, contact, leadTimeDays, mallKey })),
  }
}
