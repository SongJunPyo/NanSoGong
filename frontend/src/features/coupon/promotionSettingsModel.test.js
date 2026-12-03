import test from 'node:test'
import assert from 'node:assert/strict'
import { createApiTransport } from '../../api/auth-transport.js'
import { createCouponApi } from '../../api/coupon-server.js'
import { formFromSettings, needsGoalAgain, settingsFromForm } from './promotionSettingsModel.js'

// contracts/coupon-suggest/context.response.json 의 couponSettings 모양
const saved = {
  configured: true, goal: 'SLOW_HOURS', monthlyBudget: 100000, excludedMenuIds: [12],
  excludedHours: [{ start: '12:00', end: '13:00' }], readjustLimit: 2,
}

test('설정 응답 → 폼 → 저장 요청이 같은 모양으로 돌아간다 (configured 는 보내지 않는다)', () => {
  const { configured, ...request } = saved
  assert.equal(configured, true)
  assert.deepEqual(settingsFromForm(formFromSettings(saved)).settings, request)
})

test('저장한 적이 없으면 목표 · 예산이 비고 재조정 한도는 2', () => {
  const form = formFromSettings({ configured: false, goal: null, monthlyBudget: null, excludedMenuIds: [], excludedHours: [], readjustLimit: 2 })
  assert.deepEqual(form, { goal: null, monthlyBudget: '', excludedMenuIds: [], excludedHours: [], readjustLimit: 2 })
  const { errors } = settingsFromForm(form)
  assert.ok(errors.goal)
  assert.ok(errors.monthlyBudget)
})

test('예산은 쉼표를 빼고 원 단위 정수, 0원도 된다. 메뉴는 중복 없이', () => {
  const base = formFromSettings(saved)
  assert.equal(settingsFromForm({ ...base, monthlyBudget: '300,000' }).settings.monthlyBudget, 300000)
  assert.equal(settingsFromForm({ ...base, monthlyBudget: '0' }).settings.monthlyBudget, 0)
  assert.ok(settingsFromForm({ ...base, monthlyBudget: '1000.5' }).errors.monthlyBudget)
  assert.ok(settingsFromForm({ ...base, monthlyBudget: '-1' }).errors.monthlyBudget)
  assert.deepEqual(settingsFromForm({ ...base, excludedMenuIds: [12, 12, 3] }).settings.excludedMenuIds, [12, 3])
})

test('서버가 400 으로 거절할 형식은 보내기 전에 막는다', () => {
  const base = formFromSettings(saved)
  const errorsOf = (change) => settingsFromForm({ ...base, ...change }).errors ?? {}
  assert.ok(errorsOf({ goal: 'OFF_PEAK_SALES' }).goal)                               // #258 이전 코드
  assert.ok(errorsOf({ excludedHours: [{ start: '13:00', end: '12:00' }] }).excludedHours)
  assert.ok(errorsOf({ excludedHours: [{ start: '12:00', end: '12:00' }] }).excludedHours)
  assert.ok(errorsOf({ excludedHours: [{ start: '', end: '12:00' }] }).excludedHours)
  assert.ok(errorsOf({ excludedHours: Array(6).fill({ start: '10:00', end: '11:00' }) }).excludedHours)
  assert.ok(errorsOf({ excludedMenuIds: Array.from({ length: 51 }, (_, i) => i + 1) }).excludedMenuIds)
  assert.ok(errorsOf({ readjustLimit: 3 }).readjustLimit)
  assert.equal(settingsFromForm({ ...base, excludedHours: [] }).errors, undefined)   // 제외 시간대 없음도 된다
})

test('저장했지만 목표가 비어 오면 다시 고르라고 안내한다', () => {
  assert.equal(needsGoalAgain({ configured: true, goal: null }), true)
  assert.equal(needsGoalAgain({ configured: false, goal: null }), false)
  assert.equal(needsGoalAgain(saved), false)
})

test('설정 HTTP: 조회 GET · 저장 PUT 통째로', async () => {
  const calls = []
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-only', sessionEpoch: 1 }),
    fetcher: async (url, options) => { calls.push({ url, options }); return { ok: true, status: 200, json: async () => saved } } })
  const api = createCouponApi(transport.request)
  assert.deepEqual(await api.getSettings(11), saved)
  const { settings } = settingsFromForm(formFromSettings(saved))
  await api.saveSettings(11, settings)
  assert.deepEqual(calls.map((c) => [c.options.method ?? 'GET', c.url]), [
    ['GET', '/api/stores/11/coupons/settings'],
    ['PUT', '/api/stores/11/coupons/settings'],
  ])
  assert.deepEqual(JSON.parse(calls[1].options.body), settings)
})
