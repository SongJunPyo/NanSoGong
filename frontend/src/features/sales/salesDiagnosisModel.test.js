import test from 'node:test'
import assert from 'node:assert/strict'
import { diagnosisDescription, diagnosisDelta, diagnosisFactorLevel, diagnosisHeadline, diagnosisHours, diagnosisPeak, diagnosisPeriodLabel, diagnosisVisibleHours, diagnosisWindow } from './salesDiagnosisModel.js'

const hourly = () => Array.from({ length: 24 }, (_, hour) => ({ hour, salesAmount: 0, orderCount: 0 }))

test('요인 카드 강조는 서버 증감률 크기로 구분하고 미수신은 비슷함으로 표시하지 않는다', () => {
  assert.equal(diagnosisFactorLevel(-7.4, -0.6), 'PRIMARY')
  assert.equal(diagnosisFactorLevel(-0.6, -7.4), 'SIMILAR')
  assert.equal(diagnosisFactorLevel(-3.9, -5), 'CHANGED')
  assert.equal(diagnosisFactorLevel(-5, -3.9), 'PRIMARY')
  assert.equal(diagnosisFactorLevel(0, 0), 'SIMILAR')
  assert.equal(diagnosisFactorLevel(1, 0.9), 'PRIMARY')
  assert.equal(diagnosisFactorLevel(null, 5), 'UNAVAILABLE')
  assert.equal(diagnosisFactorLevel('invalid', 5), 'UNAVAILABLE')
  assert.equal(diagnosisFactorLevel(5, null), 'CHANGED')
})

test('조회 날짜·기간·증감은 동적으로 표시하고 미수신과 실제 0을 구분한다', () => {
  assert.equal(diagnosisPeriodLabel({ from: '2026-12-01', to: '2026-12-01' }), '12.1(화)')
  assert.equal(diagnosisPeriodLabel({ from: '2026-11-01', to: '2026-11-07' }), '11.1~11.7')
  assert.equal(diagnosisHeadline({ amount: -295000 }), '매출이 295,000원 줄었어요')
  assert.equal(diagnosisHeadline({ amount: 0 }), '매출은 이전 기간과 같아요')
  assert.match(diagnosisHeadline({ amount: null }), /자료가 부족/)
  assert.equal(diagnosisDelta(30, 'orderCount'), '▲ +30건')
  assert.equal(diagnosisDelta(-226, 'averageOrderValue'), '▼ −226원')
  assert.equal(diagnosisDelta(0), '변동 없음')
  assert.equal(diagnosisDelta(null), '비교 불가')
})

test('두 시간 증감과 전체 증감으로 집중 시간대·기여율을 계산한다', () => {
  const current = hourly(), previous = hourly()
  current[12].salesAmount = 90000
  current[13].salesAmount = 90000
  current[20].salesAmount = 60000
  const hours = diagnosisHours(current, previous)
  const peak = diagnosisPeak(hours, 240000)
  assert.deepEqual(peak, { start: 12, end: 14, current: 180000, previous: 0, delta: 180000, label: '12~14시', share: 75 })
  assert.equal(diagnosisPeak(diagnosisHours(previous, current), -240000).share, 75)
  assert.equal(diagnosisWindow(hours, 23), null)
})

test('미수신은 0으로 채우지 않고 부분 수신·100% 초과·전체 변동 없음은 기여율을 단정하지 않는다', () => {
  const current = hourly(), previous = hourly()
  current[12].salesAmount = 100
  assert.equal(diagnosisPeak(diagnosisHours(current, previous), 50).share, null)
  assert.equal(diagnosisPeak(diagnosisHours(current, previous), 0).share, null)
  const missing = diagnosisHours(current.slice(1), previous)
  assert.equal(missing[0].current, null)
  assert.equal(diagnosisPeak(missing, 100).share, null)
  assert.equal(diagnosisWindow(missing, 0), null)
  assert.equal(diagnosisPeak(diagnosisHours([], []), null), null)
  current[12].orderCount = 3
  assert.equal(diagnosisPeak(diagnosisHours(current, previous, 'orderCount'), 3).delta, 3)
})

test('기본 시간대 밖 판매도 비교 차트에서 숨기지 않는다', () => {
  const current = hourly(), previous = hourly()
  current[2].salesAmount = 100
  previous[23].salesAmount = 100
  const visible = diagnosisVisibleHours(diagnosisHours(current, previous))
  assert.equal(visible[0].hour, 2)
  assert.equal(visible.at(-1).hour, 23)
})


test('비교 기간 null은 화면 기간으로 대체하지 않고 설명에 비교 없음으로 표시한다', () => {
  const period = { from: '2026-12-04', to: '2026-12-04', compareFrom: '2026-11-27', compareTo: '2026-11-27' }
  const result = { period: { from: '2026-11-27', to: '2026-12-03' }, comparePeriod: null }
  assert.equal(diagnosisDescription(result, period), '11.27~12.3 · 비교 기간 없음')
  assert.equal(diagnosisDescription({ ...result, comparePeriod: { from: '2026-11-20', to: '2026-11-26' } }, period), '11.27~12.3 · 11.20~11.26와 비교')
})

test('전체 증가와 반대여도 절댓값이 가장 큰 변화 구간을 선택하고 기여율은 숨긴다', () => {
  const current = hourly(), previous = hourly()
  current[3].salesAmount = 200
  current[10].salesAmount = 200
  previous[18].salesAmount = 300
  const peak = diagnosisPeak(diagnosisHours(current, previous), 100)
  assert.equal(peak.delta, -300)
  assert.equal(peak.share, null)
})

test('시간대 합산 증감과 서버 전체 증감이 다르면 기여율을 표시하지 않는다', () => {
  const current = hourly(), previous = hourly()
  current[12].salesAmount = 100
  current[13].salesAmount = 100
  assert.equal(diagnosisPeak(diagnosisHours(current, previous), 400).share, null)
})
