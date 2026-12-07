import test from 'node:test'
import assert from 'node:assert/strict'
import { createPurchaseApi } from './purchase-server.js'
import { createApiTransport } from './auth-transport.js'

function setup(respond = () => ({ status: 200, body: {} })) {
  const calls = []
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-access', sessionEpoch: 1 }),
    fetcher: async (url, options) => {
      calls.push({ url, options })
      const { status, body } = respond(url, options)
      return { ok: status < 400, status, json: async () => body }
    } })
  return { api: createPurchaseApi(transport.request), calls }
}

test('거래처 HTTP 계약: 주소 · 메서드 · 본문', async () => {
  const { api, calls } = setup()
  await api.getSuppliers(11, { name: ' 쿠팡 ', size: 100 })
  await api.getSuppliers(11)
  await api.getSuppliers(11, { mallKey: ' saebyeok ', size: 1 })
  await api.createSupplier(11, { name: '새벽곳간', orderChannel: 'BROWSER', mallKey: 'saebyeok' })
  await api.updateSupplier(11, 8, { name: '새벽곳간', orderChannel: 'BROWSER', leadTimeDays: 1, mallKey: 'saebyeok' })
  await api.createSupplier(11, { name: '동네우유상회', orderChannel: 'MANUAL', contact: '010-1234-5678' })
  await api.updateSupplier(11, 7, { name: '동네우유상회', orderChannel: 'MANUAL', contact: '010-1234-5678', leadTimeDays: 0 })
  assert.deepEqual(calls.map(({ url, options }) => [options.method ?? 'GET', url]), [
    ['GET', '/api/stores/11/suppliers?name=%EC%BF%A0%ED%8C%A1&size=100'],
    ['GET', '/api/stores/11/suppliers'],
    ['GET', '/api/stores/11/suppliers?mallKey=saebyeok&size=1'],
    ['POST', '/api/stores/11/suppliers'],
    ['PUT', '/api/stores/11/suppliers/8'],
    ['POST', '/api/stores/11/suppliers'],
    ['PUT', '/api/stores/11/suppliers/7'],
  ])
  // 제휴 쇼핑몰 키는 등록 · 수정 모두 보낸다 (수정은 통째로 바꿔서 빠뜨리면 지워진다)
  assert.equal(calls[3].options.body, '{"name":"새벽곳간","orderChannel":"BROWSER","contact":null,"leadTimeDays":null,"mallKey":"saebyeok"}')
  assert.equal(calls[4].options.body, '{"name":"새벽곳간","orderChannel":"BROWSER","contact":null,"leadTimeDays":1,"mallKey":"saebyeok"}')
  assert.equal(calls[5].options.body, '{"name":"동네우유상회","orderChannel":"MANUAL","contact":"010-1234-5678","leadTimeDays":null,"mallKey":null}')
  assert.equal(calls[6].options.body, '{"name":"동네우유상회","orderChannel":"MANUAL","contact":"010-1234-5678","leadTimeDays":0,"mallKey":null}')
  assert.equal(calls[0].options.headers.Authorization, 'Bearer test-access')
})

test('매장 없음은 요청하지 않고 같은 이름 409 문구는 그대로 넘긴다', async () => {
  const message = '같은 이름의 거래처가 이미 있습니다: 쿠팡'
  const { api, calls } = setup(() => ({ status: 409, body: { code: 'CONFLICT', message } }))
  assert.throws(() => api.getSuppliers(null), /매장을 먼저 선택/)
  assert.equal(calls.length, 0)
  await assert.rejects(api.createSupplier(11, { name: '쿠팡', orderChannel: 'BROWSER' }), { message, status: 409, code: 'CONFLICT' })
})
