import test from 'node:test'
import assert from 'node:assert/strict'
import { forecastDefaultRange, forecastChartRows, forecastSegments, forecastReasonMessages } from './forecastModel.js'

test('기본 기간은 한국 이번 달이며 연도 경계·윤년을 지킨다', () => {
  assert.deepEqual(forecastDefaultRange(new Date('2026-11-30T15:00:00Z')), { from: '2026-12-01', to: '2026-12-31' })
  assert.deepEqual(forecastDefaultRange(new Date('2028-02-10T00:00:00Z')), { from: '2028-02-01', to: '2028-02-29' })
})

test('예측 그래프는 서버 날짜만 사용하고 미수신·부분합·실제 0을 바꾸지 않는다', () => {
  const model = { actual: [{ date: '2026-11-14', amount: null }], forecast: [{ date: '2026-11-15', amount: 0 }, { date: '2026-11-16', amount: null, receivedAmount: 1234 }] }
  const rows = forecastChartRows(model)
  assert.equal(rows.length, 3); assert.equal(rows[0].amount, null); assert.equal(rows[1].amount, 0); assert.equal(rows[2].amount, null)
  assert.equal(rows.at(-1).date, '2026-11-16'); assert.equal(rows[1].lower, undefined); assert.equal(rows[1].upper, undefined)
})

test('null과 실제/예측 경계에서 선을 끊고 첫 날·마지막 날·한 점·전부 미확보를 처리한다', () => {
  const rows = [{ amount: null, kind: 'actual' }, { amount: 0, kind: 'actual' }, { amount: 100, kind: 'actual' },
    { amount: 200, kind: 'forecast' }, { amount: null, kind: 'forecast' }, { amount: 300, kind: 'forecast' }, { amount: null, kind: 'forecast' }]
  assert.deepEqual(forecastSegments(rows).map((s) => s.map((r) => r.amount)), [[0, 100], [200], [300]])
  assert.deepEqual(forecastSegments([{ amount: null }]), []); assert.deepEqual(forecastSegments([]), [])
})

test('이전 자료와 최신 실행 상태 미제공·월말 미확보를 각각 안내한다', () => {
  const messages = forecastReasonMessages(['EARLIER_DATA_INCLUDED', 'LATEST_RUN_STATUS_NOT_AVAILABLE', 'FORECAST_NOT_FULLY_AVAILABLE'])
  assert.match(messages[0], /이전 날짜/); assert.match(messages[1], /구분할 수 없/); assert.match(messages[2], /월말까지 임의로 늘리지/)
})
