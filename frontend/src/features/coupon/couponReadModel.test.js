import test from 'node:test'
import assert from 'node:assert/strict'
import { couponUsageMetrics, couponComparisonMetrics, couponReasonMessages } from './couponReadModel.js'

test('미수신·부분 환불·모순의 null을 실제 0과 구분하고 계획 수량으로 사용률을 계산하지 않는다', () => {
  const unknown = couponUsageMetrics({ useCount: null, discountAmount: null, appliedSales: null, issueQty: 100, usageLimitQty: 100 })
  assert.ok(unknown.every(([, value]) => value === '확인 불가'))
  const cancelled = Object.fromEntries(couponUsageMetrics({ useCount: 0, discountAmount: 0, appliedSales: 0 }))
  assert.equal(cancelled['사용 건수'], '0건'); assert.equal(cancelled['누적 할인액'], '0원'); assert.equal(cancelled['적용 매출'], '0원')
  assert.equal(cancelled['사용률'], '확인 불가')
  const partial = Object.fromEntries(couponUsageMetrics({ useCount: null, discountAmount: '600.25', appliedSales: null }))
  assert.equal(partial['누적 할인액'], '600.25원'); assert.equal(partial['사용 건수'], '확인 불가')
})

test('전후 비교는 서버의 증감·비교 가능 여부를 사용하고 화면에서 매출 효과를 재계산하지 않는다', () => {
  const comparison = { comparable: true, before: { salesAmount: 100, orderCount: 10 }, during: { salesAmount: 200, orderCount: 20 }, salesChange: { amount: 12, rate: 3 }, orderChange: { amount: -2, rate: -4 } }
  const [sales, orders] = couponComparisonMetrics(comparison)
  assert.equal(sales.change, '+12원'); assert.equal(sales.rate, '3%'); assert.equal(orders.change, '-2건')
  const missing = couponComparisonMetrics({ ...comparison, comparable: false })
  assert.ok(missing.every((m) => m.change === '확인 불가' && m.rate === '확인 불가'))
  assert.ok(couponComparisonMetrics({}).every((m) => m.before === '확인 불가' && m.during === '확인 불가'))
})

test('수집 미연결·기록 없음·중복 미확정·비교 기간 간격은 서로 다른 안내다', () => {
  const messages = couponReasonMessages(['COLLECTION_NOT_CONNECTED', 'NO_RECEIVED_RECORDS', 'MULTIPLE_USES_PER_ORDER_UNCONFIRMED', 'NON_ADJACENT_BASELINE', 'TODAY_AND_FUTURE_EXCLUDED'])
  assert.equal(messages.length, 5)
  assert.match(messages[1], /0건이라는 뜻은 아니/)
  assert.match(messages[3], /간격/)
  assert.match(messages[4], /오늘과 미래/)
  assert.equal(couponReasonMessages(['UNKNOWN_NEW_CODE']).length, 1)
})
