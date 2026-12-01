import { request } from './client.js'
import { createInventoryApi } from './inventory-server.js'

// 실제 서버 API (#178)
export const inventoryApi = createInventoryApi(request)
