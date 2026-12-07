import test from 'node:test'
import assert from 'node:assert/strict'
import { createIntegrationApi } from './integration-server.js'
import { createApiTransport } from './auth-transport.js'

function setup(respond = () => ({ status: 200, body: {} })) {
  const calls = []
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-access', sessionEpoch: 1 }),
    fetcher: async (url, options) => {
      calls.push({ url, options })
      const { status, body } = respond(url, options)
      return { ok: status < 400, status, json: async () => body }
    } })
  return { api: createIntegrationApi(transport.request), calls }
}

test('POS 메뉴 연결 HTTP 계약: 연동 목록 · 불러오기 · 목록(상태 · 페이지) · 연결 바꾸기', async () => {
  const { api, calls } = setup()
  await api.getIntegrations(11, { provider: 'TOSS_PLACE' })
  await api.syncPosMenus(11, 3)
  await api.getPosMenuMappings(11, 3, { status: 'UNMAPPED', page: 1 })
  await api.getPosMenuMappings(11, 3)
  await api.updatePosMenuMapping(11, 3, 9, { status: 'MAPPED', menuId: 5 })
  await api.updatePosMenuMapping(11, 3, 9, { status: 'EXCLUDED' })
  assert.deepEqual(calls.map(({ url, options }) => [options.method ?? 'GET', url]), [
    ['GET', '/api/stores/11/integrations?provider=TOSS_PLACE'],
    ['POST', '/api/stores/11/integrations/3/pos-menu-mappings/sync'],
    ['GET', '/api/stores/11/integrations/3/pos-menu-mappings?page=1&size=50&status=UNMAPPED'],
    ['GET', '/api/stores/11/integrations/3/pos-menu-mappings?page=0&size=50'],
    ['PUT', '/api/stores/11/integrations/3/pos-menu-mappings/9'],
    ['PUT', '/api/stores/11/integrations/3/pos-menu-mappings/9'],
  ])
  assert.equal(calls[4].options.body, '{"status":"MAPPED","menuId":5}')
  assert.equal(calls[5].options.body, '{"status":"EXCLUDED","menuId":null}')
})

test('토스 POS 연결 · 해제 HTTP 계약', async () => {
  const { api, calls } = setup()
  await api.connectTossPlace(11, '1234567')
  await api.disconnectIntegration(11, 3)
  await api.issuePluginKey(11, 3)
  assert.deepEqual(calls.map(({ url, options }) => [options.method, url]), [
    ['POST', '/api/stores/11/integrations/toss-place'],
    ['POST', '/api/stores/11/integrations/3/disconnect'],
    ['POST', '/api/stores/11/integrations/3/plugin-key'],
  ])
  assert.equal(calls[0].options.body, '{"merchantId":"1234567"}')
})

test('토스 연결 실패는 서버 문구를 그대로 넘긴다', async () => {
  const { api } = setup(() => ({ status: 403, body: { code: 'INTEGRATION_TOSS_APP_NOT_ENABLED', message: '토스 POS 에서 난소공 앱 사용을 켜 주세요' } }))
  await assert.rejects(api.connectTossPlace(11, '403'), { message: '토스 POS 에서 난소공 앱 사용을 켜 주세요', status: 403 })
})

test('연결 규칙 오류는 서버 문구를 그대로 넘긴다', async () => {
  const { api } = setup(() => ({ status: 400, body: { code: 'INVALID_REQUEST', message: "POS 메뉴 '아메리카노' 를 먼저 앱 메뉴에 연결해 주세요" } }))
  await assert.rejects(api.updatePosMenuMapping(11, 3, 9, { status: 'MAPPED', menuId: 5 }), { message: "POS 메뉴 '아메리카노' 를 먼저 앱 메뉴에 연결해 주세요", status: 400 })
})

test('쇼핑몰 연결 HTTP 계약: 목록 · 연결 시작 · 콜백 (#465)', async () => {
  const { api, calls } = setup()
  await api.getMallConnections(11)
  await api.startMallConnect(11, 'saebyeok')
  await api.completeMallConnect(11, 'saebyeok', { state: 's', code: 'c' })
  assert.deepEqual(calls.map(({ url, options }) => [options.method ?? 'GET', url]), [
    ['GET', '/api/stores/11/integrations/malls'],
    ['POST', '/api/stores/11/integrations/malls/saebyeok/connect-requests'],
    ['POST', '/api/stores/11/integrations/malls/saebyeok/connections'],
  ])
  assert.deepEqual(JSON.parse(calls[2].options.body), { state: 's', code: 'c' })
})
