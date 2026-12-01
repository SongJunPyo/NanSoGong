import test from 'node:test'
import assert from 'node:assert/strict'
import { createHomeApi } from './home-server.js'

test('홈 GET 3개는 선택 매장·독립 페이지·월·반경·AbortSignal을 그대로 전송한다', async () => {
  const calls = []
  const signal = new AbortController().signal
  const api = createHomeApi(async (path, options) => { calls.push({ path, options }); return { storeId: 7 } })
  await api.getHomeOverview(7, { signal })
  await api.getHomeBriefing(7, { inventoryPage: 2, inventorySize: 5, receivingPage: 0, receivingSize: 10, signal })
  await api.getHomeCalendar(7, { year: 2026, month: 12, page: 1, size: 100, signal })
  assert.equal(calls[0].path, '/stores/7/home')
  const briefing = new URL(calls[1].path, 'http://localhost').searchParams
  assert.deepEqual(Object.fromEntries(briefing), { inventoryPage: '2', inventorySize: '5', receivingPage: '0', receivingSize: '10' })
  const calendar = new URL(calls[2].path, 'http://localhost').searchParams
  assert.deepEqual(Object.fromEntries(calendar), { year: '2026', month: '12', radiusMeters: '3000', page: '1', size: '100' })
  assert.ok(calls.every((call) => call.options.signal === signal && !call.options.body && !call.options.method))
})

test('매장 없이 요청하지 않고 권한/서버 오류를 빈 정상값으로 바꾸지 않는다', async () => {
  const failure = Object.assign(new Error('이 매장에 접근할 수 없어요.'), { status: 403 })
  const api = createHomeApi(async () => { throw failure })
  assert.throws(() => api.getHomeOverview(null), /매장을 먼저/)
  await assert.rejects(api.getHomeOverview(2), (error) => error === failure)
})
