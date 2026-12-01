import test from 'node:test'
import assert from 'node:assert/strict'
import { createHomeInventoryPreviewApi } from './home-inventory.js'

const at = '2026-11-23T23:59:59.999999+09:00'

test('현재 품목 목록→선택 날짜 재고 조회에서 현재 수량·부족 판정을 과거 정보로 사용하지 않는다', async () => {
  const calls = []
  const signal = new AbortController().signal
  const api = createHomeInventoryPreviewApi(async (path, options) => {
    calls.push({ path, options })
    if (path.includes('/stocks?')) return { content: [
      { itemId: 1, name: '우유', estimatedQty: 999, status: 'SHORTAGE', reorderPoint: 100 },
      { itemId: 2, name: '컵', estimatedQty: 999, status: 'ENOUGH' },
    ], totalElements: 7, number: 1, totalPages: 2, first: false, last: true }
    const initialized = path.includes('/1/stock?')
    return { itemId: initialized ? 1 : 2, unit: initialized ? 'ML' : 'EA', initialized, estimatedQty: initialized ? 0 : null, baseAt: initialized ? '2026-11-20T00:00:00Z' : null, asOf: '2026-11-23T14:59:59.999999Z' }
  })
  const data = await api.getHomeInventoryPreview(7, { at, page: 1, size: 5, signal })
  assert.equal(data.totalElements, 7)
  assert.equal(data.number, 1)
  assert.equal(data.content[0].estimatedQty, 0)
  assert.equal(data.content[1].estimatedQty, null)
  assert.equal(data.content[0].status, undefined)
  assert.equal(data.content[0].reorderPoint, undefined)
  assert.match(calls[0].path, /active=true&page=1&size=5/)
  assert.equal(new URL(calls[1].path, 'http://localhost').searchParams.get('at'), at)
  assert.ok(calls.every((call) => call.options.signal === signal))
})

test('품목 조회 실패·다른 품목·다른 기준 시각을 0이나 현재 수량으로 바꾸지 않는다', async () => {
  const items = { content: [{ itemId: 1, name: '우유', estimatedQty: 999 }] }
  const failure = new Error('과거 재고를 확인할 수 없어요.')
  for (const response of [failure, { itemId: 2, asOf: at }, { itemId: 1, asOf: '2026-12-01T00:00:00Z' }]) {
    const api = createHomeInventoryPreviewApi(async (path) => {
      if (path.includes('/stocks?')) return items
      if (response === failure) throw response
      return response
    })
    await assert.rejects(api.getHomeInventoryPreview(7, { at }))
  }
})
