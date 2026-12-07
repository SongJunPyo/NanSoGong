import test from 'node:test'
import assert from 'node:assert/strict'
import { createMenuApi } from './menu-server.js'
import { createApiTransport } from './auth-transport.js'

function setup(respond = () => ({ status: 200, body: {} })) {
  const calls = []
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-access', sessionEpoch: 1 }),
    fetcher: async (url, options) => {
      calls.push({ url, options })
      const { status, body } = respond(url, options)
      return { ok: status < 400, status, json: async () => body }
    } })
  return { api: createMenuApi(transport.request), calls }
}

test('메뉴 HTTP 계약: 주소 · 메서드 · 본문', async () => {
  const { api, calls } = setup((url, options) => options.method === 'DELETE' ? { status: 204 } : { status: 200, body: { content: [{ id: 3 }] } })
  await api.getMenus(11)
  await api.createMenu(11, { name: '라떼', price: 5000 })
  await api.updateMenu(11, 5, { name: '라떼', price: 5500 })
  await api.changeSaleStatus(11, 5, 'SOLD_OUT')
  assert.equal(await api.deleteMenu(11, 5), null)
  await api.restoreMenu(11, 5)
  await api.createOption(11, 5, { name: '샷', price: 500 })
  await api.updateOption(11, 5, 6, { name: '샷', price: 0 })
  await api.getCategories(11)
  await api.createCategory(11, { name: '시즌', group: 'DRINK', seasonal: true })
  await api.saveRecipe(11, 5, { items: [{ itemId: 1, quantity: 18, appliesTo: 'ALL' }] })
  await api.getAnalysis(11, { from: '2026-11-23', to: '2026-11-29', group: 'FOOD' })
  await api.getAnalysis(11, { from: '2026-11-23', to: '2026-11-29', group: 'ALL' })
  assert.deepEqual(await api.getRecipeItems(11), [{ id: 3 }])
  assert.deepEqual(calls.map(({ url, options }) => [options.method ?? 'GET', url]), [
    ['GET', '/api/stores/11/menus'],
    ['POST', '/api/stores/11/menus'],
    ['PUT', '/api/stores/11/menus/5'],
    ['PATCH', '/api/stores/11/menus/5/sale-status'],
    ['DELETE', '/api/stores/11/menus/5'],
    ['POST', '/api/stores/11/menus/5/restore'],
    ['POST', '/api/stores/11/menus/5/options'],
    ['PUT', '/api/stores/11/menus/5/options/6'],
    ['GET', '/api/stores/11/menus/categories'],
    ['POST', '/api/stores/11/menus/categories'],
    ['PUT', '/api/stores/11/menus/5/recipe'],
    ['GET', '/api/stores/11/menus/analysis?from=2026-11-23&to=2026-11-29&group=FOOD'],
    ['GET', '/api/stores/11/menus/analysis?from=2026-11-23&to=2026-11-29'],
    ['GET', '/api/stores/11/inventory-items?active=true&size=500&sort=name'],
  ])
  assert.equal(calls[3].options.body, '{"saleStatus":"SOLD_OUT"}')
  assert.equal(calls[10].options.body, '{"items":[{"itemId":1,"quantity":18,"appliesTo":"ALL"}],"suggestionId":null}')
  assert.equal(calls[0].options.headers.Authorization, 'Bearer test-access')
})

test('서버 오류 메시지를 그대로 넘기고 매장이 없으면 요청하지 않는다', async () => {
  const { api, calls } = setup(() => ({ status: 409, body: { code: 'CONFLICT', message: '삭제된 메뉴예요. 메뉴 기록에서 먼저 복구해 주세요' } }))
  await assert.rejects(api.updateMenu(11, 5, {}), { message: '삭제된 메뉴예요. 메뉴 기록에서 먼저 복구해 주세요', status: 409, code: 'CONFLICT' })
  assert.throws(() => api.getMenus(null), /매장을 먼저 선택/)
  assert.equal(calls.length, 1)
})

test('AI 신메뉴 추천 HTTP 계약: 방향 · 메뉴 종류 · 재료 · 요청 전송과 목록 · 상세 · 메뉴 추가', async () => {
  const { api, calls } = setup(() => ({ status: 200, body: {} }))
  await api.startNewMenuSuggestion(11, { focus: '  겨울 음료 ', direction: 'STOCK', menuGroup: 'DRINK', itemIds: [3, 1], keyword: null })
  await api.startNewMenuSuggestion(11, { focus: '   ', direction: 'TREND', menuGroup: 'FOOD', itemIds: null, keyword: '딸기' })
  await api.getNewMenuSuggestions(11)
  await api.getNewMenuSuggestion(11, 41)
  await api.addSuggestedMenu(11, 41, { menu: { name: '뱅쇼', price: 6500 }, items: [{ itemId: 1, quantity: 10, appliesTo: 'ALL' }] })
  await api.getMenuSetting(11)
  await api.updateMenuSetting(11, 35)
  await api.getTrendKeywords(11)
  await api.getNewMenuRunningJob(11)
  await api.getRecipeDraftRunningJob(11, 5)
  assert.deepEqual(calls.map(({ url, options }) => [options.method ?? 'GET', url]), [
    ['POST', '/api/stores/11/menus/new-menu-suggestions'],
    ['POST', '/api/stores/11/menus/new-menu-suggestions'],
    ['GET', '/api/stores/11/menus/new-menu-suggestions'],
    ['GET', '/api/stores/11/menus/new-menu-suggestions/41'],
    ['POST', '/api/stores/11/menus/new-menu-suggestions/41/menus'],
    ['GET', '/api/stores/11/menus/settings'],
    ['PUT', '/api/stores/11/menus/settings'],
    ['GET', '/api/stores/11/agent/trend-keywords'],
    ['GET', '/api/stores/11/menus/new-menu-suggestions/running-job'],   // 진행 중 작업 (#574)
    ['GET', '/api/stores/11/menus/5/recipe-drafts/running-job'],
  ])
  assert.deepEqual(JSON.parse(calls[0].options.body), { focus: '겨울 음료', direction: 'STOCK', menuGroup: 'DRINK', itemIds: [3, 1], keyword: null })
  assert.deepEqual(JSON.parse(calls[1].options.body), { focus: null, direction: 'TREND', menuGroup: 'FOOD', itemIds: null, keyword: '딸기' })
  assert.equal(calls[4].options.body, '{"menu":{"name":"뱅쇼","price":6500},"items":[{"itemId":1,"quantity":10,"appliesTo":"ALL"}]}')
  assert.equal(calls[6].options.body, '{"targetCostRate":35}')
})

test('AI 메뉴 개선 추천 HTTP 계약: 후보 · 메뉴별 목록 · 상세 · 그룹별 목표 원가율', async () => {
  const { api, calls } = setup(() => ({ status: 200, body: {} }))
  await api.getImproveCandidates(11)
  await api.getImproveSuggestions(11, 5)
  await api.getImproveSuggestion(11, 5, 41)
  await api.updateGroupCostRates(11, { milkDrinkCostRate: 28 })
  await api.getImproveRunningJob(11, 5)
  assert.deepEqual(calls.map(({ url, options }) => [options.method ?? 'GET', url]), [
    ['GET', '/api/stores/11/menus/improve-candidates'],
    ['GET', '/api/stores/11/menus/5/improve-suggestions'],
    ['GET', '/api/stores/11/menus/5/improve-suggestions/41'],
    ['PUT', '/api/stores/11/menus/settings/group-cost-rates'],
    ['GET', '/api/stores/11/menus/5/improve-suggestions/running-job'],   // 진행 중 작업 (#574)
  ])
  assert.equal(calls[3].options.body, '{"drinkCostRate":null,"milkDrinkCostRate":28,"dessertCostRate":null}')   // 보내지 않은 칸은 null (서버가 비운다)
})
