import test from 'node:test'
import assert from 'node:assert/strict'
import { createNotificationApi } from './notification-server.js'
import { createApiTransport } from './auth-transport.js'

function setup(respond = () => ({ status: 200, body: { content: [], last: true, totalPages: 1 } })) {
  const calls = []
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-access', sessionEpoch: 1 }),
    fetcher: async (url, options) => {
      calls.push({ url, options })
      const { status, body } = respond(url, options)
      return { ok: status < 400, status, json: async () => body }
    } })
  return { api: createNotificationApi(transport.request), calls }
}

const pageOf = (url) => Number(new URL(url, 'http://x').searchParams.get('page'))

test('알림 HTTP 계약: 결정 전(PENDING · NEEDS_FIX) 제안을 쪽마다 100개씩', async () => {
  const { api, calls } = setup()
  await api.getOpenSuggestions(11)
  await api.getOpenSuggestions(11, { page: 2 })
  assert.deepEqual(calls.map(({ url, options }) => [options.method ?? 'GET', url]), [
    ['GET', '/api/stores/11/agent/suggestions?status=PENDING&status=NEEDS_FIX&page=0&size=100'],
    ['GET', '/api/stores/11/agent/suggestions?status=PENDING&status=NEEDS_FIX&page=2&size=100'],
  ])
})

test('알림 전체: 마지막 쪽까지 모으고, 쪽 사이에 밀려 두 번 온 번호는 한 번만', async () => {
  const pages = [
    { content: [{ suggestionId: 1 }, { suggestionId: 2 }], last: false, totalPages: 3 },
    { content: [{ suggestionId: 2 }, { suggestionId: 3 }], last: false, totalPages: 3 },
    { content: [{ suggestionId: 4 }], last: true, totalPages: 3 },
  ]
  const { api, calls } = setup((url) => ({ status: 200, body: pages[pageOf(url)] }))
  const all = await api.getAllOpenSuggestions(11)
  assert.deepEqual(all.content.map((s) => s.suggestionId), [1, 2, 3, 4])
  assert.equal(all.complete, true)
  assert.equal(calls.length, 3)
})

test('알림 전체: 최대 10쪽(1,000개)에서 멈추면 complete = false', async () => {
  const { api, calls } = setup((url) => ({ status: 200, body: { content: [{ suggestionId: pageOf(url) }], last: false, totalPages: 50 } }))
  const all = await api.getAllOpenSuggestions(11)
  assert.equal(calls.length, 10)
  assert.equal(all.content.length, 10)
  assert.equal(all.complete, false)
})

test('알림 HTTP 계약: 매장이 없으면 부르지 않는다 · 서버 오류는 그대로 던진다', async () => {
  const { api, calls } = setup(() => ({ status: 403, body: { code: 'FORBIDDEN', message: '내 매장이 아니에요' } }))
  assert.throws(() => api.getOpenSuggestions(null), /매장을 먼저 선택/)
  await assert.rejects(api.getAllOpenSuggestions(11))
  assert.equal(calls.length, 1)
})

test('재고 알림 확인 (#404): POST …/inventory-items/stock-alerts/{id}/decisions · 기본은 ACKNOWLEDGED', async () => {
  const { api, calls } = setup(() => ({ status: 200, body: { suggestionId: 7, status: 'ACKNOWLEDGED' } }))
  await api.decideStockAlert(11, 7)
  await api.decideStockAlert(11, 8, 'REJECTED')
  assert.deepEqual(calls.map(({ url, options }) => [options.method, url, JSON.parse(options.body)]), [
    ['POST', '/api/stores/11/inventory-items/stock-alerts/7/decisions', { decision: 'ACKNOWLEDGED' }],
    ['POST', '/api/stores/11/inventory-items/stock-alerts/8/decisions', { decision: 'REJECTED' }],
  ])
  assert.throws(() => api.decideStockAlert(null, 7), /매장을 먼저 선택/)
})

test('재고 알림 확인: 서버 오류는 상태 코드와 함께 던진다 (화면이 409 를 처리된 것으로 본다)', async () => {
  const { api } = setup(() => ({ status: 409, body: { code: 'CONFLICT', message: '이미 처리한 알림이에요' } }))
  await assert.rejects(api.decideStockAlert(11, 7), (error) => error.status === 409)
})
