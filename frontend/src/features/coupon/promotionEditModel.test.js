import test from 'node:test'
import assert from 'node:assert/strict'
import { createApiTransport } from '../../api/auth-transport.js'
import { createCouponApi } from '../../api/coupon-server.js'
import { canEdit, changeReasonText, conditionFromForm, formFromPayload, rejectedValidation, couponNameTimeRanges } from './promotionEditModel.js'

// contracts/coupon-suggest/validate.request.json 의 모양 (Python 은 금액을 문자열로 보낸다)
const payload = {
  name: '평일 오후 라떼 500원', goal: 'SLOW_HOURS', menuIds: [10], discountType: 'AMOUNT', discountValue: '500',
  validFrom: '2026-12-01', validTo: '2026-12-14', timeRanges: [{ start: '14:00', end: '17:00' }],
  daysOfWeek: ['MON', 'TUE', 'WED', 'THU', 'FRI'], issueQty: 30, usageLimitQty: null, reason: '한가한 오후 방문을 늘립니다',
}

test('payload → 폼 → 조건이 같은 모양으로 돌아간다 (금액은 숫자, 목표는 그대로)', () => {
  const { condition, errors } = conditionFromForm(formFromPayload(payload))
  assert.equal(errors, undefined)
  assert.deepEqual(condition, { ...payload, discountValue: 500 })
})

test('요일은 월 → 일 순서 · 중복 없이, 메뉴도 중복 없이, 빈 사용 한도는 null', () => {
  const form = { ...formFromPayload(payload), daysOfWeek: ['SUN', 'MON', 'SUN'], menuIds: [11, 10, 11], usageLimitQty: ' ' }
  const { condition } = conditionFromForm(form)
  assert.deepEqual(condition.daysOfWeek, ['MON', 'SUN'])
  assert.deepEqual(condition.menuIds, [11, 10])
  assert.equal(condition.usageLimitQty, null)
  const all = conditionFromForm({ ...formFromPayload(payload), daysOfWeek: [], timeRanges: [] }).condition
  assert.deepEqual([all.daysOfWeek, all.timeRanges], [[], []])   // 매일 · 하루 종일
})

test('서버가 400 으로 거절할 형식은 보내기 전에 막는다', () => {
  const base = formFromPayload(payload)
  const errorsOf = (change) => conditionFromForm({ ...base, ...change }).errors ?? {}
  assert.ok(errorsOf({ name: '  ' }).name)
  assert.ok(errorsOf({ menuIds: [] }).menuIds)
  assert.ok(errorsOf({ discountValue: '500.5' }).discountValue)                 // 정액은 원 단위
  assert.ok(errorsOf({ discountValue: '0' }).discountValue)
  assert.equal(errorsOf({ discountType: 'RATE', discountValue: '12.5' }).discountValue, undefined)   // 정률은 소수 허용
  assert.ok(errorsOf({ discountType: 'RATE', discountValue: '100' }).discountValue)
  assert.ok(errorsOf({ discountType: 'RATE', discountValue: '0.5' }).discountValue)
  assert.ok(errorsOf({ validTo: '2026-11-30' }).period)
  assert.ok(errorsOf({ validFrom: '' }).period)
  assert.ok(errorsOf({ timeRanges: [{ start: '22:00', end: '02:00' }] }).timeRanges)   // 자정을 넘기면 두 구간
  assert.ok(errorsOf({ timeRanges: Array(6).fill({ start: '10:00', end: '11:00' }) }).timeRanges)
  assert.ok(errorsOf({ issueQty: '0' }).issueQty)
  assert.ok(errorsOf({ issueQty: '1.5' }).issueQty)
  assert.ok(errorsOf({ usageLimitQty: '-1' }).usageLimitQty)
  assert.ok(errorsOf({ reason: '' }).reason)
  assert.ok(errorsOf({ goal: null }).goal)
})

test('고칠 수 있는 추천: 검토 대기 · 보류 · 검증 실패 보류. 사전 점검 보류 · 결정 · 대체는 아니다', () => {
  const coupon = (status, stage) => ({ suggestionType: 'COUPON', status, evidence: { stage } })
  assert.equal(canEdit(coupon('PENDING')), true)
  assert.equal(canEdit(coupon('ON_HOLD')), true)
  assert.equal(canEdit(coupon('NEEDS_FIX', 'VALIDATION')), true)
  assert.equal(canEdit(coupon('NEEDS_FIX', 'PRECHECK')), false)
  assert.equal(canEdit(coupon('APPROVED')), false)
  assert.equal(canEdit(coupon('SUPERSEDED')), false)
  assert.equal(canEdit({ suggestionType: 'MENU', status: 'PENDING' }), false)
})

test('수정 이유: 칩과 직접 입력을 합치고, 둘 다 없으면 null', () => {
  assert.equal(changeReasonText('할인이 너무 커요', ' 300원이면 좋겠어요 '), '할인이 너무 커요 · 300원이면 좋겠어요')
  assert.equal(changeReasonText(null, ' '), null)
  assert.equal(changeReasonText('시간대가 안 맞아요', ''), '시간대가 안 맞아요')
})

test('수정 HTTP: 본문 { condition, changeReason } · 422 는 err.details.validation 으로 받는다', async () => {
  const calls = []
  const validation = { valid: false, issues: [{ code: 'LOW_MARGIN', menuId: 10, message: '마진이 낮아요' }], calculated: null }
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-only', sessionEpoch: 1 }),
    fetcher: async (url, options) => {
      calls.push({ url, options })
      return calls.length === 1
        ? { ok: true, status: 201, json: async () => ({ suggestionId: 42 }) }
        : { ok: false, status: 422, json: async () => ({ code: 'COUPON_CONDITION_INVALID', message: '조건이 맞지 않아요', validation }) }
    } })
  const api = createCouponApi(transport.request)
  const condition = conditionFromForm(formFromPayload(payload)).condition
  assert.deepEqual(await api.editSuggestion(11, 41, { condition, changeReason: ' 할인이 너무 커요 ' }), { suggestionId: 42 })
  assert.equal(calls[0].url, '/api/stores/11/coupons/suggestions/41/edits')
  assert.equal(calls[0].options.method, 'POST')
  assert.deepEqual(JSON.parse(calls[0].options.body), { condition, changeReason: '할인이 너무 커요' })

  const error = await api.editSuggestion(11, 41, { condition }).catch((e) => e)
  assert.equal(error.message, '조건이 맞지 않아요')
  assert.equal(error.code, 'COUPON_CONDITION_INVALID')
  assert.deepEqual(rejectedValidation(error), validation)
  assert.equal(JSON.parse(calls[1].options.body).changeReason, null)
  assert.equal(rejectedValidation({ status: 409, details: { validation } }), null)   // 422 만
  assert.throws(() => api.editSuggestion(11, 41, { condition, changeReason: '가'.repeat(501) }), /500자/)
})


test('쿠폰 이름의 시간 변경은 단일 시간대 길이를 보존하고 명시한 범위도 반영한다', () => {
  assert.deepEqual(couponNameTimeRanges('15시 아메리카노 할인', [{ start: '14:00', end: '17:00' }]), [{ start: '15:00', end: '18:00' }])
  assert.deepEqual(couponNameTimeRanges('오후 3시 30분 라떼', []), [{ start: '15:30', end: '16:30' }])
  assert.deepEqual(couponNameTimeRanges('15:00~17:30 할인', []), [{ start: '15:00', end: '17:30' }])
  assert.deepEqual(couponNameTimeRanges('오전 12시 할인', []), [{ start: '00:00', end: '01:00' }])
  for (const name of ['오후 할인', '24시 할인', '115시 할인', '25:00 할인', '15:90 할인', '23시 할인', '14시 또는 17시 할인']) assert.equal(couponNameTimeRanges(name), null, name)
  assert.equal(couponNameTimeRanges('15시 할인', [{ start: '10:00', end: '11:00' }, { start: '16:00', end: '18:00' }]), null)
})

test('직접 등록 폼은 AI 목표·근거를 만들지 않고 조건을 확인하며 실제 추천 수정 검증은 유지한다', () => {
  const form = formFromPayload({ ...payload, goal: null, reason: '' })
  assert.ok(conditionFromForm(form).errors.goal)
  assert.ok(conditionFromForm(form).errors.reason)
  assert.equal(conditionFromForm(form, { manual: true }).condition.goal, null)
  assert.ok(conditionFromForm({ ...form, menuIds: [] }, { manual: true }).errors.menuIds)
})
