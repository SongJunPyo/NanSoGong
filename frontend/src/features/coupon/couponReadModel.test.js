import test from 'node:test'
import assert from 'node:assert/strict'
import { couponCollectionView, couponUsageReasons, couponUsageMetrics, couponComparisonMetrics, couponReasonMessages, couponPageAfterShrink, formatCouponCount, formatCouponRate } from './couponReadModel.js'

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
  assert.equal(sales.change, '+12원'); assert.equal(sales.rate, '+3%'); assert.equal(orders.change, '-2건')
  const missing = couponComparisonMetrics({ ...comparison, comparable: false })
  assert.ok(missing.every((m) => m.change === '확인 불가' && m.rate === '확인 불가'))
  assert.ok(couponComparisonMetrics({}).every((m) => m.before === '확인 불가' && m.during === '확인 불가'))
})

test('증감의 양수만 +를 붙이고 실제 수치·0·음수·미수신은 구분한다', () => {
  assert.equal(formatCouponCount(2, true), '+2건'); assert.equal(formatCouponRate(3, true), '+3%')
  assert.equal(formatCouponCount(2), '2건'); assert.equal(formatCouponRate(3), '3%')
  assert.equal(formatCouponCount(0, true), '0건'); assert.equal(formatCouponRate(0, true), '0%')
  assert.equal(formatCouponCount(-2, true), '-2건'); assert.equal(formatCouponRate(-3, true), '-3%')
  assert.equal(formatCouponCount(null, true), '확인 불가'); assert.equal(formatCouponRate(null, true), '확인 불가')
  const [, orders] = couponComparisonMetrics({ comparable: true, orderChange: { amount: 2, rate: 3 } })
  assert.equal(orders.change, '+2건'); assert.equal(orders.rate, '+3%')
})

test('혜택·내역 결과 감소 시 마지막 페이지로 이동하고 0건에서는 첫 페이지를 유지한다', () => {
  assert.equal(couponPageAfterShrink(2, 2), 1)
  assert.equal(couponPageAfterShrink(3, 1), 0)
  assert.equal(couponPageAfterShrink(2, 0), 0)
  assert.equal(couponPageAfterShrink(0, 0), null)
  assert.equal(couponPageAfterShrink(1, 2), null)
  assert.equal(couponPageAfterShrink(1, undefined), null)
})

test('수집 미연결·기록 없음·중복 미확정·비교 기간 간격은 서로 다른 안내다', () => {
  const messages = couponReasonMessages(['COLLECTION_NOT_CONNECTED', 'NO_RECEIVED_RECORDS', 'MULTIPLE_USES_PER_ORDER_UNCONFIRMED', 'NON_ADJACENT_BASELINE', 'TODAY_AND_FUTURE_EXCLUDED'])
  assert.equal(messages.length, 5)
  assert.match(messages[1], /0건이라는 뜻은 아니/)
  assert.match(messages[3], /간격/)
  assert.match(messages[4], /오늘과 미래/)
  assert.equal(couponReasonMessages(['UNKNOWN_NEW_CODE']).length, 1)
})


test('수신 상태 실패·미수신·플러그인·시연 출처를 구분하며 실패한 상태의 숫자를 재사용하지 않는다', () => {
  assert.match(couponCollectionView({ status: 'NOT_RECEIVED', provenance: 'NONE' }).title, /아직 받은/)
  const failed = couponCollectionView({ status: 'UNAVAILABLE', provenance: 'PLUGIN_REPORTED', recordedPluginUses: 3 })
  assert.equal(failed.pluginUses, null)
  assert.equal(failed.source, '출처 확인 불가')
  assert.match(failed.reasons[0], /성과 수치는 계속/)
  assert.equal(couponCollectionView({ status: 'PARTIAL', provenance: 'DEMO' }).source, '시연 기록')
  assert.equal(couponCollectionView({ status: 'PARTIAL', provenance: 'PLUGIN_REPORTED' }).source, 'POS 플러그인이 보낸 기록')
  assert.match(couponCollectionView(null).title, /확인하지 못/)
})

test('새 수신 상태가 있으면 옛 고정 미연결·출처 안내를 제거하고 미수신을 0건으로 바꾸지 않는다', () => {
  const usage = { status: 'NO_RECORDS', useCount: 0, discountAmount: 0, appliedSales: 0, missingReasons: ['COLLECTION_NOT_CONNECTED', 'PROVENANCE_UNVERIFIED', 'NO_RECEIVED_RECORDS'] }
  assert.equal(couponUsageReasons(usage, { status: 'PARTIAL' }).length, 1)
  assert.ok(couponUsageMetrics(usage).every(([, value]) => value === '확인 불가'))
  assert.equal(Object.fromEntries(couponUsageMetrics({ status: 'RECORDED_ONLY', useCount: 0, discountAmount: 0, appliedSales: 0 }))['사용 건수'], '0건')
})
