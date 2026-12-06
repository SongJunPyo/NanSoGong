import assert from 'node:assert/strict'
import { test } from 'node:test'
import { overviewAnalysisPeriod, overviewChartOptions, overviewComparison, overviewComparisonCaption, overviewComparisonLabel, overviewPeakIndex, overviewRange, overviewRangeError, overviewShift, overviewTrendParams, overviewChangeText, selectOverviewDate } from './overviewModel.js'

const today = '2026-12-03'

test('일간·주간·월간·연간은 영업일 양끝을 포함하고 현재 기간은 오늘까지만 조회한다', () => {
  assert.deepEqual(overviewRange('DAY', today, today), { from: today, to: today })
  assert.deepEqual(overviewRange('WEEK', today, today), { from: '2026-11-30', to: today })
  assert.deepEqual(overviewRange('MONTH', today, today), { from: '2026-12-01', to: today })
  assert.deepEqual(overviewRange('YEAR', today, today), { from: '2026-01-01', to: today })
  assert.deepEqual(overviewRange('WEEK', '2026-01-01', today), { from: '2025-12-29', to: '2026-01-04' })
  assert.deepEqual(overviewRange('MONTH', '2024-02-29', today), { from: '2024-02-01', to: '2024-02-29' })
})

test('기간 이동은 월·연도 경계에서 넘치지 않으며 오늘 이후 이동을 막는다', () => {
  assert.deepEqual(overviewShift({ from: '2026-12-01', to: today }, 'MONTH', -1, today), { from: '2026-11-01', to: '2026-11-30' })
  assert.deepEqual(overviewShift({ from: '2026-01-01', to: today }, 'YEAR', -1, today), { from: '2025-01-01', to: '2025-12-31' })
  assert.equal(overviewShift({ from: today, to: today }, 'DAY', 1, today), null)
  assert.equal(overviewShift({ from: '2026-01-01', to: today }, 'YEAR', 1, today), null)
})

test('일간은 지난주 같은 요일, 월간·연간은 같은 날짜까지 비교하고 윤일을 보정한다', () => {
  assert.deepEqual(overviewComparison({ from: today, to: today }, 'DAY'), { from: '2026-11-26', to: '2026-11-26' })
  assert.deepEqual(overviewComparison({ from: '2024-02-01', to: '2024-02-29' }, 'YEAR'), { from: '2023-02-01', to: '2023-02-28' })
  assert.deepEqual(overviewComparison({ from: '2026-03-01', to: '2026-03-31' }, 'MONTH'), { from: '2026-02-01', to: '2026-02-28' })
  assert.match(overviewComparisonLabel({ from: today, to: today }, 'DAY', today), /지난주 목요일 하루 전체/)
  assert.equal(overviewChangeText({ amount: 0 }, '지난주'), '실매출이 지난주와 같아요.')
  assert.match(overviewChangeText({ amount: -1000 }, '지난주'), /1,000원 낮아요/)
  assert.doesNotMatch(overviewChangeText({ amount: null }, '지난주'), /0원/)
})

test('달력의 연속 두 클릭으로 범위를 완성하고 역순·동일 날짜·다시 선택을 처리한다', () => {
  const first = selectOverviewDate({ from: '2026-11-01', to: today, next: 'from' }, '2026-11-29')
  assert.equal(first.next, 'to')
  assert.deepEqual(selectOverviewDate(first, today), { from: '2026-11-29', to: today, next: 'from' })
  assert.deepEqual(selectOverviewDate(first, '2026-11-27'), { from: '2026-11-27', to: '2026-11-29', next: 'from' })
  assert.deepEqual(selectOverviewDate(first, '2026-11-29'), { from: '2026-11-29', to: '2026-11-29', next: 'from' })
  assert.equal(selectOverviewDate(selectOverviewDate(first, today), '2026-12-01').next, 'to')
})

test('일간 이동과 달력 하루 직접 지정은 지난주 같은 요일·비교 날짜·AI 진단 기준을 통일한다', () => {
  const range = { from: '2026-12-02', to: '2026-12-02' }
  for (const mode of ['DAY', 'CUSTOM']) {
    assert.deepEqual(overviewComparison(range, mode), { from: '2026-11-25', to: '2026-11-25' })
    assert.equal(overviewComparisonCaption(range, mode), '지난주 같은 요일(11.25)')
    assert.equal(overviewComparisonLabel(range, mode, today), '지난주 수요일')
    assert.equal(overviewAnalysisPeriod(range, mode, today).compareFrom, '2026-11-25')
  }
  assert.deepEqual(overviewComparison({ from: '2027-01-03', to: '2027-01-03' }, 'CUSTOM'), { from: '2026-12-27', to: '2026-12-27' })
  assert.deepEqual(overviewComparison({ from: '2026-12-01', to: '2026-12-02' }, 'CUSTOM'), { from: '2026-11-29', to: '2026-11-30' })
  assert.match(overviewComparisonCaption({ from: '2026-12-01', to: '2026-12-07' }, 'WEEK'), /지난주 같은 기간\(11\.24 – 11\.30\)/)
})

test('연간 366일은 허용하고 367일·미래·역순 기간은 거절한다', () => {
  assert.equal(overviewRangeError({ from: '2024-01-01', to: '2024-12-31' }, today), '')
  assert.ok(overviewRangeError({ from: '2023-12-31', to: '2024-12-31' }, today))
  assert.ok(overviewRangeError({ from: today, to: '2026-12-04' }, today))
  assert.ok(overviewRangeError({ from: today, to: '2026-12-01' }, today))
})

test('일간 AI 버튼은 완료된 최근 7일을 사용하고 과거 일간은 그대로 분석한다', () => {
  assert.deepEqual(overviewAnalysisPeriod({ from: today, to: today }, 'DAY', today), { from: '2026-11-26', to: '2026-12-02', compareFrom: '2026-11-19', compareTo: '2026-11-25' })
  assert.deepEqual(overviewAnalysisPeriod({ from: '2026-11-30', to: '2026-11-30' }, 'DAY', today), { from: '2026-11-30', to: '2026-11-30', compareFrom: '2026-11-23', compareTo: '2026-11-23' })
})

test('주·월 추이는 별도의 이력을 조회하고 연간 평균 차트도 금액을 프론트에서 합산하지 않는다', () => {
  assert.deepEqual(overviewTrendParams({ from: '2026-11-30', to: today }, 'WEEK', 'WEEK', today), { from: '2026-10-19', to: '2026-11-29', groupBy: 'WEEK' })
  assert.deepEqual(overviewTrendParams({ from: '2026-12-01', to: today }, 'MONTH', 'MONTH', today), { from: '2026-04-01', to: '2026-11-30', groupBy: 'MONTH' })
  assert.ok(overviewChartOptions('YEAR').some((item) => item.value === 'WEEKDAY'))
  assert.ok(overviewChartOptions('MONTH').some((item) => item.value === 'HOUR_AVERAGE'))
})

test('시간대 최고값은 금액·건수를 따로 고르고 동률은 첫 칸 하나만 강조한다', () => {
  const buckets = [{ salesAmount: null, orderCount: null }, { salesAmount: 3000, orderCount: 1 }, { salesAmount: 3000, orderCount: 4 }, { salesAmount: 0, orderCount: 0 }]
  assert.equal(overviewPeakIndex(buckets, 'salesAmount'), 1)
  assert.equal(overviewPeakIndex(buckets, 'orderCount'), 2)
  assert.equal(overviewPeakIndex([{ salesAmount: 0 }, { salesAmount: 0 }], 'salesAmount'), 0)
  assert.equal(overviewPeakIndex([{ salesAmount: null }, { salesAmount: NaN }], 'salesAmount'), null)
  assert.equal(overviewPeakIndex([], 'salesAmount'), null)
})
