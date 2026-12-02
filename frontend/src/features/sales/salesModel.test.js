import assert from 'node:assert/strict'
import test from 'node:test'
import {
  formatSalesChangeAmount, formatSalesCompact, formatSalesCount, formatSalesExpenseCompact, formatSalesRate, formatSalesWon, salesBucketLabel,
  salesComparisonRange, salesConnectionNotice, salesDayLabel, salesDefaultGroupBy, salesExpenseNotice, salesGapPath, salesPresetRange, salesReceivedLabel, salesTrendNotice, trimSalesHours,
} from './salesModel.js'

test('기간 바로가기: 오늘 · 이번 주(월요일 시작) · 이번 달', () => {
  assert.deepEqual(salesPresetRange('today', '2026-12-03'), { from: '2026-12-03', to: '2026-12-03' })
  assert.deepEqual(salesPresetRange('week', '2026-12-03'), { from: '2026-11-30', to: '2026-12-03' }) // 목요일 → 월요일
  assert.deepEqual(salesPresetRange('week', '2026-11-30'), { from: '2026-11-30', to: '2026-11-30' }) // 월요일
  assert.deepEqual(salesPresetRange('week', '2026-12-06'), { from: '2026-11-30', to: '2026-12-06' }) // 일요일
  assert.deepEqual(salesPresetRange('month', '2026-12-03'), { from: '2026-12-01', to: '2026-12-03' })
})

test('비교 기간: 어제 · 지난주 같은 요일 · 지난달 같은 날 · 직접 지정은 바로 앞 같은 길이', () => {
  assert.deepEqual(salesComparisonRange({ from: '2026-12-01', to: '2026-12-01' }, 'today'), { from: '2026-11-30', to: '2026-11-30' })
  assert.deepEqual(salesComparisonRange({ from: '2026-11-30', to: '2026-12-03' }, 'week'), { from: '2026-11-23', to: '2026-11-26' })
  assert.deepEqual(salesComparisonRange({ from: '2026-03-01', to: '2026-03-31' }, 'month'), { from: '2026-02-01', to: '2026-02-28' })
  assert.deepEqual(salesComparisonRange({ from: '2026-11-11', to: '2026-11-20' }, 'custom'), { from: '2026-11-01', to: '2026-11-10' })
})

test('추이 기본 단위는 기간 길이에 맞춘다', () => {
  assert.equal(salesDefaultGroupBy({ from: '2026-11-01', to: '2026-11-01' }), 'HOUR')
  assert.equal(salesDefaultGroupBy({ from: '2026-11-01', to: '2026-11-07' }), 'DAY')
  assert.equal(salesDefaultGroupBy({ from: '2026-11-01', to: '2026-11-30' }), 'WEEK')
  assert.equal(salesDefaultGroupBy({ from: '2026-06-01', to: '2026-11-30' }), 'MONTH')
  assert.equal(salesDefaultGroupBy({ from: '2025-12-01', to: '2026-11-30' }), 'MONTH')
})

test('추이 안내는 1·2·6·7·8·30·31일과 월 경계에서 분기한다', () => {
  const range = (to) => ({ from: '2026-12-01', to: `2026-12-${String(to).padStart(2, '0')}` })
  assert.equal(salesTrendNotice(range(1), 'HOUR'), '')
  assert.match(salesTrendNotice(range(1), 'DAY'), /최소 2일/)
  assert.match(salesTrendNotice(range(2), 'HOUR'), /하루만/)
  assert.equal(salesTrendNotice(range(2), 'DAY'), '')
  assert.match(salesTrendNotice(range(6), 'WEEK'), /7일/)
  assert.equal(salesTrendNotice(range(7), 'WEEK'), '')
  for (const days of [8, 30, 31]) {
    assert.match(salesTrendNotice(range(days), 'DAY'), /8일 이상/)
    assert.equal(salesTrendNotice(range(days), 'WEEK'), '')
    assert.match(salesTrendNotice(range(days), 'MONTH'), /다른 월/)
  }
  assert.equal(salesTrendNotice({ from: '2026-11-30', to: '2026-12-02' }, 'MONTH'), '')
})

test('월초·주초에도 이번 달은 주별, 이번 주는 일별 선택 의도를 유지한다', () => {
  const oneDay = { from: '2026-12-01', to: '2026-12-01' }
  assert.equal(salesDefaultGroupBy(oneDay, 'month'), 'WEEK')
  assert.equal(salesDefaultGroupBy(oneDay, 'week'), 'DAY')
  assert.equal(salesTrendNotice(oneDay, 'WEEK', 'month'), '')
  assert.equal(salesTrendNotice(oneDay, 'DAY', 'week'), '')
  assert.match(salesTrendNotice(oneDay, 'HOUR', 'week'), /하루만/)
  assert.match(salesTrendNotice(oneDay, 'DAY', 'month'), /이번 달 매출은 주별/)
  assert.equal(salesDefaultGroupBy(oneDay, 'custom'), 'HOUR')
})

test('받지 못한 값(null)은 0원이 아니라 — , 0원은 0원으로 보여 준다', () => {
  assert.equal(formatSalesWon(null), '—')
  assert.equal(formatSalesWon(undefined), '—')
  assert.equal(formatSalesWon(0), '0원')
  assert.equal(formatSalesWon(1234567), '1,234,567원')
  assert.equal(formatSalesCount(null), '—')
  assert.equal(formatSalesCount(0), '0건')
  assert.equal(formatSalesCompact(null), '—')
  assert.equal(formatSalesCompact(0), '0')
  assert.equal(formatSalesCompact(500), '0.1만 미만')
  assert.equal(formatSalesCompact(1234567), '123.5만')
})

test('증감률이 null 이면 0% 가 아니라 비교 불가', () => {
  assert.equal(formatSalesRate(null), '비교 불가')
  assert.equal(formatSalesRate({ amount: 1000, rate: null }), '비교 불가')
  assert.equal(formatSalesRate({ amount: 0, rate: 0 }), '0.0%')
  assert.equal(formatSalesRate({ amount: 500, rate: 12.5 }), '+12.5%')
  assert.equal(formatSalesRate({ amount: -500, rate: -3.2 }), '−3.2%')
  assert.equal(formatSalesChangeAmount({ amount: null, rate: null }), '')
  assert.equal(formatSalesChangeAmount({ amount: -12000, rate: -3.2 }), '−12,000원')
})

test('받은 범위 안내 · POS 연동 상태', () => {
  assert.equal(salesDayLabel('2026-10-01', { receivedFrom: '2026-11-01' }), '수집 시작 전')
  assert.equal(salesDayLabel('2026-11-02', { receivedFrom: '2026-11-01' }), '받은 자료 없음')
  assert.equal(salesReceivedLabel({ receivedFrom: null }), '아직 받은 판매 자료가 없어요.')
  assert.equal(salesReceivedLabel({ receivedFrom: '2023-12-02', syncedUntil: null }), '받은 판매: 2023.12.2부터 · POS 마지막 동기화 시각 확인 불가')
  assert.equal(salesReceivedLabel({ receivedFrom: '2023-12-02', syncedUntil: '2026-11-30T20:13:19Z' }), '받은 판매: 2023.12.2부터 · POS 12월 1일 05:13 기준')
  assert.match(salesConnectionNotice([]), /연동이 되어 있지 않아요/)
  assert.equal(salesConnectionNotice([{ status: 'CONNECTED' }]), '')
  assert.match(salesConnectionNotice([{ status: 'CONNECTED' }, { status: 'EXPIRED' }]), /인증 만료/)
})

test('추이 칸 이름과 시간 자르기, 받지 못한 칸에서 선 끊기', () => {
  assert.equal(salesBucketLabel({ hour: 9 }, 'HOUR'), '9시')
  assert.equal(salesBucketLabel({ start: '2026-11-03' }, 'DAY'), '11.3')
  assert.equal(salesBucketLabel({ start: '2026-10-27' }, 'WEEK'), '10.27 주')
  assert.equal(salesBucketLabel({ start: '2026-11-01' }, 'MONTH'), '26.11월')
  const hours = Array.from({ length: 24 }, (_, hour) => ({ hour, salesAmount: hour >= 8 && hour <= 20 && hour !== 12 ? 1000 : 0 }))
  assert.deepEqual(trimSalesHours(hours).map((hour) => hour.hour), [8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20])
  assert.deepEqual(trimSalesHours(hours.map((hour) => ({ ...hour, salesAmount: null }))), [])
  // 전액 할인: 매출 0원 · 주문 2건인 시간도 판매가 있었던 시간이다
  const freeOnly = Array.from({ length: 24 }, (_, hour) => ({ hour, salesAmount: 0, orderCount: hour === 9 ? 2 : 0 }))
  assert.deepEqual(trimSalesHours(freeOnly).map((hour) => hour.hour), [9])
  const freeEdge = hours.map((hour) => (hour.hour === 7 ? { ...hour, salesAmount: 0, orderCount: 1 } : hour))
  assert.equal(trimSalesHours(freeEdge)[0].hour, 7)
  assert.equal(salesGapPath([{ x: 0, y: 10 }, { x: 1, y: 20 }, { x: 2, y: null }, { x: 3, y: 5 }, { x: 4, y: 6 }]), 'M 0 10 L 1 20 M 3 5 L 4 6')
})

test('재무 캘린더 운영 비용: 미확인 분류 안내, 0원 칸은 비운다', () => {
  assert.equal(salesExpenseNotice({ unconfirmed: [] }), '')
  assert.equal(salesExpenseNotice(), '')
  assert.equal(salesExpenseNotice({ unconfirmed: [{ category: 'RENT' }, { category: 'PAYROLL' }, { category: 'RENT' }] }),
    '임대료 · 인건비 비용을 아직 확인하지 않았어요. 비용이 없는 날이 실제로 0원인지 알 수 없어요.')
  assert.equal(formatSalesExpenseCompact(0), '')
  assert.equal(formatSalesExpenseCompact(null), '')
  assert.equal(formatSalesExpenseCompact(33333), '3.3만')
  assert.equal(formatSalesExpenseCompact(500), '0.1만 미만')
})
