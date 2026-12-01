import test from 'node:test'
import assert from 'node:assert/strict'
import { createNotificationApi } from './notification-server.js'
import { createApiTransport } from './auth-transport.js'

function setup(respond = () => ({ status: 200, body: { content: [] } })) {
  const calls = []
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-access', sessionEpoch: 1 }),
    fetcher: async (url, options) => {
      calls.push({ url, options })
      const { status, body } = respond(url, options)
      return { ok: status < 400, status, json: async () => body }
    } })
  return { api: createNotificationApi(transport.request), calls }
}

test('알림 HTTP 계약: 결정 전(PENDING · NEEDS_FIX) 제안만 한 번에 100개까지', async () => {
  const { api, calls } = setup()
  await api.getOpenSuggestions(11)
  assert.deepEqual(calls.map(({ url, options }) => [options.method ?? 'GET', url]), [
    ['GET', '/api/stores/11/agent/suggestions?status=PENDING&status=NEEDS_FIX&size=100'],
  ])
})

test('알림 HTTP 계약: 매장이 없으면 부르지 않는다 · 서버 오류는 그대로 던진다', async () => {
  const { api, calls } = setup(() => ({ status: 403, body: { code: 'FORBIDDEN', message: '내 매장이 아니에요' } }))
  assert.throws(() => api.getOpenSuggestions(null), /매장을 먼저 선택/)
  await assert.rejects(api.getOpenSuggestions(11))
  assert.equal(calls.length, 1)
})
