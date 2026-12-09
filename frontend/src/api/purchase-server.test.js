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
  await api.deleteSupplier(11, 7)
  assert.deepEqual(calls.map(({ url, options }) => [options.method ?? 'GET', url]), [
    ['GET', '/api/stores/11/suppliers?name=%EC%BF%A0%ED%8C%A1&size=100'],
    ['GET', '/api/stores/11/suppliers'],
    ['GET', '/api/stores/11/suppliers?mallKey=saebyeok&size=1'],
    ['POST', '/api/stores/11/suppliers'],
    ['PUT', '/api/stores/11/suppliers/8'],
    ['POST', '/api/stores/11/suppliers'],
    ['PUT', '/api/stores/11/suppliers/7'],
    ['DELETE', '/api/stores/11/suppliers/7'],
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

test('발주 제안 · 주문 대기 HTTP 계약: 주소 · 메서드 · 본문', async () => {
  const { api, calls } = setup()
  await api.startSuggestion(11, [86])
  await api.getAgentJob(11, 61)
  await api.getSuggestion(11, 9)
  await api.getOpenSuggestions(11)
  await api.editSuggestion(11, 9, { candidates: [{ candidateId: 'C1', qty: 75 }], reason: 'STOCK_SITUATION' })
  await api.decideSuggestion(11, 9, { decision: 'APPROVED', candidateId: 'C2' })
  await api.decideSuggestion(11, 9, { decision: 'REJECTED', reason: '지금은 필요 없어요' })
  await api.getQueues(11)
  await api.removeQueueLine(11, 5, 12)
  await api.searchAlternatives(11, 9)
  await api.regenerateSuggestion(11, 9)
  assert.deepEqual(calls.map(({ url, options }) => [options.method ?? 'GET', url]), [
    ['POST', '/api/stores/11/purchase-orders/suggestion-jobs'],
    ['GET', '/api/stores/11/agent/jobs/61'],
    ['GET', '/api/stores/11/agent/suggestions/9'],
    ['GET', '/api/stores/11/agent/suggestions?type=PURCHASE&status=PENDING&status=ON_HOLD&page=0&size=50'],
    ['POST', '/api/stores/11/purchase-orders/suggestions/9/edits'],
    ['POST', '/api/stores/11/purchase-orders/suggestions/9/decisions'],
    ['POST', '/api/stores/11/purchase-orders/suggestions/9/decisions'],
    ['GET', '/api/stores/11/purchase-orders/queues'],
    ['POST', '/api/stores/11/purchase-orders/5/lines/12/removal'],
    ['POST', '/api/stores/11/purchase-orders/suggestions/9/alternative-jobs'],
    ['POST', '/api/stores/11/purchase-orders/suggestions/9/regenerations'],
  ])
  assert.equal(calls[0].options.body, '{"itemIds":[86]}')
  assert.equal(calls[4].options.body, '{"candidates":[{"candidateId":"C1","qty":75}],"reason":"STOCK_SITUATION","reasonText":null}')
  assert.equal(calls[5].options.body, '{"decision":"APPROVED","reason":null,"candidateId":"C2"}')
  assert.equal(calls[6].options.body, '{"decision":"REJECTED","reason":"지금은 필요 없어요","candidateId":null}')
  assert.equal(calls[8].options.body, undefined)
  assert.equal(calls[9].options.body, undefined)
  assert.equal(calls[10].options.body, undefined)
  assert.throws(() => api.startSuggestion(null, [86]), /매장을 먼저 선택/)
})

test('주문서 · 결제 확인 HTTP 계약: 주소 · 메서드 · 본문 (#408)', async () => {
  const { api, calls } = setup()
  await api.createCheckout(11, 5)
  await api.checkPayment(11, 'CK-1')
  await api.getAwaitingPayments(11)
  await api.getOrder(11, 5)
  await api.getOrders(11, { statuses: ['REQUESTED', 'RECEIVED'] })
  assert.deepEqual(calls.map(({ url, options }) => [options.method ?? 'GET', url]), [
    ['POST', '/api/stores/11/purchase-orders/5/checkouts'],
    ['POST', '/api/stores/11/purchase-orders/payment-checks'],
    ['GET', '/api/stores/11/purchase-orders/checkouts'],
    ['GET', '/api/stores/11/purchase-orders/5'],
    ['GET', '/api/stores/11/purchase-orders?status=REQUESTED&status=RECEIVED&page=0&size=50'],
  ])
  assert.equal(calls[0].options.body, undefined)
  assert.equal(calls[1].options.body, '{"checkoutId":"CK-1"}')
})

test('입고 확정 HTTP 계약: 주소 · 본문 · Idempotency-Key', async () => {
  const { api, calls } = setup()
  const lines = [{ purchaseOrderItemId: 3, arrivedQty: 10, normalQty: 9, damagedQty: 1, wrongQty: 0, expiryDate: null }]
  await api.confirmReceipt(11, 5, lines, 'key-1')
  assert.equal(calls[0].url, '/api/stores/11/purchase-orders/5/receipts')
  assert.equal(calls[0].options.method, 'POST')
  assert.equal(calls[0].options.headers['Idempotency-Key'], 'key-1')
  assert.deepEqual(JSON.parse(calls[0].options.body), { lines })
})

test('안 온 수량 정리 · 발주 취소 HTTP 계약: 주소 · 본문', async () => {
  const { api, calls } = setup()
  await api.closeLine(11, 5, 3, '품절')
  await api.cancelOrder(11, 5)
  assert.deepEqual(calls.map(({ url, options }) => [options.method, url, options.body]), [
    ['POST', '/api/stores/11/purchase-orders/5/lines/3/close', '{"reason":"품절"}'],
    ['POST', '/api/stores/11/purchase-orders/5/cancel', '{"reason":null}'],
  ])
})
