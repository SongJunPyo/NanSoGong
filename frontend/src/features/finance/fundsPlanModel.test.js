import test from 'node:test'
import assert from 'node:assert/strict'
import { fundsNumber, parkingNotice } from './fundsPlanModel.js'

test('입력하지 않은 잔액은 0과 구분하고 선택 입력만 null을 허용한다', () => {
  for (const value of ['', ' ', null, undefined]) {
    assert.throws(() => fundsNumber(value))
    assert.equal(fundsNumber(value, { optional: true }), null)
  }
  assert.equal(fundsNumber('0'), 0)
  assert.equal(fundsNumber('1,234.50'), 1234.5)
  assert.equal(fundsNumber('-500.25', { negative: true }), -500.25)
})

test('손상된 금액·과도한 정밀도·안전 범위를 벗어난 금액을 거절한다', () => {
  for (const value of ['-1', '1.001', '1e3', 'NaN', 'Infinity', '9007199254740992', '12원']) assert.throws(() => fundsNumber(value))
})

test('여유액 미확인의 사유를 잔액·비율·결제일·예측·비용으로 구분한다', () => {
  const data = { projection: { status: 'AVAILABLE' }, reserveAmount: 100, undatedExpenses: 0 }
  assert.match(parkingNotice(null), /조회/)
  assert.match(parkingNotice({ ...data, projection: { status: 'NEEDS_BALANCE' } }), /잔액/)
  assert.match(parkingNotice({ ...data, reserveAmount: null }), /비율/)
  assert.match(parkingNotice({ ...data, undatedExpenses: 1 }), /결제일/)
  assert.match(parkingNotice({ ...data, projection: { status: 'FORECAST_INCOMPLETE' } }), /예측/)
  assert.match(parkingNotice(data), /비용/)
})


test('당월 매출이 일부만 수신되면 보관 가능액 대신 자료 확인을 안내한다', () => {
  const data = { asOfDate: '2026-12-04', receivedSalesDays: 1, monthSales: 1000,
    projection: { status: 'AVAILABLE' }, reserveAmount: null, undatedExpenses: 0 }
  assert.match(parkingNotice(data), /매출 자료/)
  assert.match(parkingNotice({ ...data, receivedSalesDays: 4 }), /비율/)
})
