import { inventory } from '@/features/inventory/mock'
import { request } from './client.js'
import { createInventoryApi } from './inventory-server.js'

// 실제 서버 API (#178)
export const inventoryApi = createInventoryApi(request)

// ---- 임시 목업: 품목 등록 · 수정 화면(ItemEditPage) 전용. #178 Step 5 에서 그 화면을 서버로 옮기면 이 아래와 features/inventory/mock.js 를 지운다 ----
// 새로고침하면 초기화된다. 매장마다 상태를 따로 둔다
const itemsByStore = new Map()
let newSequence = 1

function itemsFor(storeId) {
  if (!itemsByStore.has(storeId)) itemsByStore.set(storeId, inventory.map((item) => ({ ...item })))
  return itemsByStore.get(storeId)
}

export async function getInventory(storeId) {
  return itemsFor(storeId).map((item) => ({ ...item }))
}

/** 품목 저장 — 있는 품목이면 수정, 없으면(예: new) 새로 추가 */
export async function saveInventoryItem(storeId, id, patch) {
  const items = itemsFor(storeId)
  if (items.some((item) => item.id === id)) {
    const saved = items.map((item) => (item.id === id ? { ...item, ...patch } : item))
    itemsByStore.set(storeId, saved)
    return saved.find((item) => item.id === id)
  }
  const created = { id: `item-${newSequence++}`, ...patch }
  itemsByStore.set(storeId, [...items, created])
  return created
}
