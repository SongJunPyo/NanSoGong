import test from 'node:test'
import assert from 'node:assert/strict'
import { createInventoryApi } from './inventory-server.js'
import { createApiTransport } from './auth-transport.js'

function setup(respond = () => ({ status: 200, body: {} })) {
  const calls = []
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-access', sessionEpoch: 1 }),
    fetcher: async (url, options) => {
      calls.push({ url, options })
      const { status, body } = respond(url, options)
      return { ok: status < 400, status, json: async () => body }
    } })
  return { api: createInventoryApi(transport.request), calls }
}

test('재고 HTTP 계약: 주소 · 메서드', async () => {
  const { api, calls } = setup((url, options) => options.method === 'PATCH' ? { status: 204 } : { status: 200, body: { content: [] } })
  await api.getItems(11, { name: ' 우유 ', active: true, size: 200 })
  await api.getItem(11, 3)
  await api.createItem(11, { name: '우유' })
  await api.updateItem(11, 3, { name: '우유' })
  assert.equal(await api.deactivateItem(11, 3), null)
  assert.equal(await api.reactivateItem(11, 3), null)
  await api.getStockSummaries(11, { statuses: ['SHORTAGE', 'CHECK_NEEDED'], active: true, size: 200 })
  await api.getStockSummaries(11, { name: '', statuses: [] })
  await api.getStockAt(11, 3, { at: '2026-11-30T18:00:00+09:00' })
  await api.getStockAt(11, 3)
  await api.getStockCounts(11, 3, { page: 1, size: 20 })
  await api.getTransactions(11, 3, { page: 0, size: 20 })
  await api.setInitialStock(11, 3, { countedQty: 4000, countedAt: '2026-11-30T09:00:00+09:00' })
  await api.recordStockCount(11, 3, { countedQty: 3500, countedAt: '2026-11-30T18:00:00+09:00', memo: '마감' })
  await api.recordStockAdjustment(11, 3, { type: 'DISPOSAL', qty: 500, occurredAt: '2026-11-30T18:10:00+09:00', idempotencyKey: 'key-1' })
  assert.deepEqual(calls.map(({ url, options }) => [options.method ?? 'GET', url]), [
    ['GET', '/api/stores/11/inventory-items?name=%EC%9A%B0%EC%9C%A0&active=true&size=200'],
    ['GET', '/api/stores/11/inventory-items/3'],
    ['POST', '/api/stores/11/inventory-items'],
    ['PUT', '/api/stores/11/inventory-items/3'],
    ['PATCH', '/api/stores/11/inventory-items/3/deactivate'],
    ['PATCH', '/api/stores/11/inventory-items/3/reactivate'],
    ['GET', '/api/stores/11/inventory-items/stocks?active=true&status=SHORTAGE&status=CHECK_NEEDED&size=200'],
    ['GET', '/api/stores/11/inventory-items/stocks'],
    // + 는 URL 에서 공백이 되므로 %2B 로 나가야 한다
    ['GET', '/api/stores/11/inventory-items/3/stock?at=2026-11-30T18%3A00%3A00%2B09%3A00'],
    ['GET', '/api/stores/11/inventory-items/3/stock'],
    ['GET', '/api/stores/11/inventory-items/3/stock-counts?page=1&size=20'],
    ['GET', '/api/stores/11/inventory-items/3/transactions?page=0&size=20'],
    ['POST', '/api/stores/11/inventory-items/3/initial-stock'],
    ['POST', '/api/stores/11/inventory-items/3/stock-counts'],
    ['POST', '/api/stores/11/inventory-items/3/stock-adjustments'],
  ])
  assert.equal(calls[0].options.headers.Authorization, 'Bearer test-access')
})

test('저장 본문은 관리 단위 수량 그대로, 폐기 · 손실은 Idempotency-Key 헤더를 붙인다', async () => {
  const { api, calls } = setup()
  await api.setInitialStock(11, 3, { countedQty: 4000, countedAt: '2026-11-30T09:00:00+09:00' })
  await api.recordStockCount(11, 3, { countedQty: 3500.5, countedAt: '2026-11-30T18:00:00+09:00', memo: '마감' })
  await api.recordStockAdjustment(11, 3, { type: 'LOSS', qty: 200, occurredAt: '2026-11-30T18:10:00+09:00', memo: '쏟음', idempotencyKey: 'key-1' })
  assert.equal(calls[0].options.body, '{"countedQty":4000,"countedAt":"2026-11-30T09:00:00+09:00","memo":null}')
  assert.equal(calls[1].options.body, '{"countedQty":3500.5,"countedAt":"2026-11-30T18:00:00+09:00","memo":"마감"}')
  assert.equal(calls[2].options.body, '{"type":"LOSS","qty":200,"occurredAt":"2026-11-30T18:10:00+09:00","memo":"쏟음"}')
  assert.equal(calls[2].options.headers['Idempotency-Key'], 'key-1')
  assert.equal(calls[2].options.headers.Authorization, 'Bearer test-access')
})

test('구매 설정: 주소 · 본문 (빠진 칸은 null 로 보내 지운다)', async () => {
  const { api, calls } = setup()
  await api.getPurchaseSetting(11, 3)
  await api.updatePurchaseSetting(11, 3, { defaultSupplierId: 7, purchaseConfig: { searchKeyword: '우유 1L' } })
  await api.updatePurchaseSetting(11, 3, {})
  assert.deepEqual(calls.map(({ url, options }) => [options.method ?? 'GET', url]), [
    ['GET', '/api/stores/11/inventory-items/3/purchase-setting'],
    ['PUT', '/api/stores/11/inventory-items/3/purchase-setting'],
    ['PUT', '/api/stores/11/inventory-items/3/purchase-setting'],
  ])
  assert.equal(calls[1].options.body, '{"defaultSupplierId":7,"purchaseConfig":{"searchKeyword":"우유 1L"}}')
  assert.equal(calls[2].options.body, '{"defaultSupplierId":null,"purchaseConfig":null}')
})

test('부족 기준 설정: 하루 예상 사용량까지 본문에 넣고, 빠진 칸은 null 로 보낸다', async () => {
  const { api, calls } = setup()
  await api.updateReorderSetting(11, 3, { mode: 'AUTO', bufferDays: 2, expectedDailyUse: 6000 })
  await api.updateReorderSetting(11, 3, { mode: 'MANUAL', bufferDays: 1, manualReorderPoint: 5000 })
  assert.equal(calls[0].url, '/api/stores/11/inventory-items/3/reorder-setting')
  assert.equal(calls[0].options.method, 'PUT')
  assert.equal(calls[0].options.body, '{"mode":"AUTO","bufferDays":2,"manualReorderPoint":null,"expectedDailyUse":6000}')
  assert.equal(calls[1].options.body, '{"mode":"MANUAL","bufferDays":1,"manualReorderPoint":5000,"expectedDailyUse":null}')
  await api.updateReorderSetting(11, 3, { mode: 'AUTO', bufferDays: 1, orderCycleDays: 2 })
  assert.equal(calls[2].options.body, '{"mode":"AUTO","bufferDays":1,"manualReorderPoint":null,"expectedDailyUse":null,"orderCycleDays":2}')
})

test('키 없는 폐기 · 손실, 매장 없음은 요청하지 않고 서버 오류 문구는 그대로 넘긴다', async () => {
  const message = '초기 재고가 이미 있습니다. 수량을 고치려면 실사를 등록하세요: 3'
  const { api, calls } = setup(() => ({ status: 409, body: { code: 'CONFLICT', message } }))
  assert.throws(() => api.recordStockAdjustment(11, 3, { type: 'DISPOSAL', qty: 1, occurredAt: '2026-11-30T18:10:00+09:00' }), /중복 저장 방지 키/)
  assert.throws(() => api.getStockSummaries(null), /매장을 먼저 선택/)
  assert.equal(calls.length, 0)
  await assert.rejects(api.setInitialStock(11, 3, { countedQty: 1, countedAt: '2026-11-30T09:00:00+09:00' }),
    { message, status: 409, code: 'CONFLICT' })
})
