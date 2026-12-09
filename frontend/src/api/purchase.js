import { request } from './client.js'
import { createPurchaseApi } from './purchase-server.js'

// 실제 서버 API: 거래처 · 발주 제안 · 주문 대기 · 발주 · 입고
export const purchaseApi = createPurchaseApi(request)
