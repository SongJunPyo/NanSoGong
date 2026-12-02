import test from 'node:test'
import assert from 'node:assert/strict'
import { createMenuApi } from '../../api/menu-server.js'
import { createApiTransport } from '../../api/auth-transport.js'
import { menuSalesEmptyMessage, menuSalesQuantity, menuSalesRange } from './menuSalesModel.js'

test('일·주·월은 한국 어제까지 1·7·28일이며 연도·윤년 경계를 유지한다', () => {
  const now = new Date('2026-11-30T16:00:00Z')
  assert.deepEqual(menuSalesRange('day', now), { from: '2026-11-30', to: '2026-11-30' })
  assert.deepEqual(menuSalesRange('week', now), { from: '2026-11-24', to: '2026-11-30' })
  assert.deepEqual(menuSalesRange('month', now), { from: '2026-11-03', to: '2026-11-30' })
  assert.deepEqual(menuSalesRange('week', new Date('2026-01-01T00:00:00Z')), { from: '2025-12-25', to: '2025-12-31' })
  assert.deepEqual(menuSalesRange('month', new Date('2024-03-01T00:00:00Z')), { from: '2024-02-02', to: '2024-02-29' })
})

test('한국 자정을 지나면 같은 일·주·월 선택도 새 어제까지로 이동한다', () => {
  const before = new Date('2026-12-01T14:59:59Z')
  const after = new Date('2026-12-01T15:00:01Z')
  for (const period of ['day', 'week', 'month']) {
    const previous = menuSalesRange(period, before)
    const next = menuSalesRange(period, after)
    assert.equal(previous.to, '2026-11-30')
    assert.equal(next.to, '2026-12-01')
    assert.notEqual(next.from, previous.from)
  }
})

test('판매 미수신은 확인 불가이고 실제 0은 0개다', () => {
  assert.equal(menuSalesQuantity(null), '확인 불가')
  assert.equal(menuSalesQuantity(undefined), '확인 불가')
  assert.equal(menuSalesQuantity(0), '0개')
  assert.equal(menuSalesQuantity(1234), '1,234개')
})

const received = { received: true, previousReceived: true, menus: [{ eligible: true, quantity: 0 }] }

test('분석·비교 미수신은 빈 순위나 실제 0원으로 해석하지 않는다', () => {
  for (const key of ['received', 'previousReceived']) {
    const data = { ...received, [key]: false }
    assert.match(menuSalesEmptyMessage(data, 'popular'), /자료가 부족/)
    assert.match(menuSalesEmptyMessage(data, 'poor'), /자료가 부족/)
  }
})

test('등록 메뉴 없음·실제 판매 0·감소 없음·판단 제외를 구분한다', () => {
  assert.match(menuSalesEmptyMessage({ ...received, menus: [] }, 'popular'), /분석할 메뉴가 없어요/)
  assert.match(menuSalesEmptyMessage(received, 'popular'), /판매된 인기 대상 메뉴가 없어요/)
  assert.match(menuSalesEmptyMessage(received, 'poor'), /판매가 줄어든 메뉴가 없어요/)
  const excluded = { ...received, menus: [{ eligible: false, excludedReason: 'NO_PREVIOUS_SALES', quantity: 10 }] }
  assert.match(menuSalesEmptyMessage(excluded, 'poor'), /판단 제외 사유/)
  assert.doesNotMatch(menuSalesEmptyMessage(excluded, 'poor'), /판매가 줄어든 메뉴가 없어요/)
})

test('기간 선택 → 기존 메뉴 분석 HTTP → 서버 순위·null·제외 사유를 보존한다', async () => {
  const calls = []
  const top = { menuId: 9, name: '서버 인기 메뉴', rank: 1, quantity: 12, eligible: true, changeRate: 20 }
  const poor = { menuId: 7, name: '서버 부진 메뉴', rank: 3, quantity: 3, eligible: true, changeRate: -50 }
  const missing = { menuId: 5, name: '비교 미수신 메뉴', rank: null, quantity: null, eligible: false, changeRate: null, excludedReason: 'NOT_RECEIVED' }
  const body = { ...received, menus: [top, missing, poor], popular: [top], poor: [poor] }
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-only', sessionEpoch: 1 }),
    fetcher: async (url, options) => { calls.push({ url, options }); return { ok: true, status: 200, json: async () => body } } })
  const api = createMenuApi(transport.request)
  const signal = new AbortController().signal
  const data = await api.getAnalysis(11, { ...menuSalesRange('week', new Date('2026-11-30T16:00:00Z')), group: 'ALL' }, { signal })
  assert.equal(calls[0].url, '/api/stores/11/menus/analysis?from=2026-11-24&to=2026-11-30')
  assert.equal(calls[0].options.signal, signal)
  assert.equal(calls[0].options.headers.Authorization, 'Bearer test-only')
  assert.deepEqual(data.popular, [top])
  assert.deepEqual(data.poor, [poor])
  assert.deepEqual(data.menus[1], missing)
  assert.equal(menuSalesQuantity(data.menus[1].quantity), '확인 불가')
})
