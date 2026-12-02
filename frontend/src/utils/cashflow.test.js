import test from 'node:test'
import assert from 'node:assert/strict'
import { cashflowConnectionNotice, cashflowDayKnown, cashflowDayLabel, cashflowDefaultRange, cashflowMonthCells, cashflowMonthRange, cashflowMonthSelection, cashflowRangeError, shiftCashflowMonth } from './cashflow.js'
import { formatCashflowAmount, formatCashflowCompact, formatCashflowSyncedAt, formatCashflowTime } from './format.js'

test('한국 시간의 월 시작일과 오늘을 초기 기간으로 사용한다', () => {
  assert.deepEqual(cashflowDefaultRange(new Date('2026-11-30T15:01:00Z')), { from: '2026-12-01', to: '2026-12-01' })
})

test('조회 범위 밖 월 이동은 월 전체를 조회하고 현재 달은 오늘까지만 조회한다', () => {
  assert.deepEqual(cashflowMonthRange('2026-11', '2026-12-02'), { from: '2026-11-01', to: '2026-11-30' })
  assert.deepEqual(cashflowMonthRange('2026-12', '2026-12-02'), { from: '2026-12-01', to: '2026-12-02' })
  assert.deepEqual(cashflowMonthRange('2024-02', '2026-12-02'), { from: '2024-02-01', to: '2024-02-29' })
  assert.deepEqual(cashflowMonthRange(shiftCashflowMonth('2026-01', -1), '2026-12-02'), { from: '2025-12-01', to: '2025-12-31' })
})

test('기간 양 끝을 포함해 최대 366일과 윤년·실제 날짜를 검증한다', () => {
  assert.equal(cashflowRangeError({ from: '2024-01-01', to: '2024-12-31' }), '')
  assert.match(cashflowRangeError({ from: '2024-01-01', to: '2025-01-01' }), /366/)
  assert.equal(cashflowRangeError({ from: '2026-11-30', to: '2026-11-30' }), '')
  assert.match(cashflowRangeError({ from: '2026-11-30', to: '2026-11-29' }), /빠를/)
  assert.match(cashflowRangeError({ from: '2026-02-29', to: '2026-03-01' }), /올바른/)
  assert.match(cashflowRangeError({ from: '', to: '' }), /모두/)
})

test('부분 월로 이동해도 선택 날짜가 조회 범위를 벗어나지 않는다', () => {
  const range = { from: '2026-10-15', to: '2026-12-02' }
  assert.equal(cashflowMonthSelection('2026-10', range), range.from)
  assert.equal(cashflowMonthSelection('2026-11', range), '2026-11-01')
  assert.equal(cashflowMonthSelection('2026-12', range), range.to)
  assert.equal(cashflowMonthSelection('2026-11', { from: '2026-11-15', to: '2026-11-20' }), '2026-11-20')
})

test('미수신과 실제 0원·음수 순입출금·소액을 구분한다', () => {
  assert.equal(formatCashflowAmount(null), '확인 불가')
  assert.equal(formatCashflowAmount(undefined), '확인 불가')
  assert.equal(formatCashflowAmount(0, true), '0원')
  assert.equal(formatCashflowAmount(-1200.25, true), '−1,200.25원')
  assert.equal(formatCashflowAmount(5000, true), '+5,000원')
  assert.equal(formatCashflowCompact(1, 'OUT'), '−0.1만 미만')
  assert.equal(formatCashflowCompact(null, 'IN'), '—')
})

test('수집 전·미수신·시각 미확인을 구분하고 수신된 0원과 범위 밖 실제 거래는 보존한다', () => {
  const coverage = { receivedFrom: '2026-11-02', syncedUntil: '2026-11-02T15:10:00Z' } // 한국 11/3
  const unknown = (date) => ({ date, inAmount: null, outAmount: null, netAmount: null })
  assert.equal(cashflowDayLabel(unknown('2026-11-01'), coverage), '수집 시작 전')
  assert.equal(cashflowDayLabel(unknown('2026-11-04'), coverage), '아직 받지 못함')
  assert.equal(cashflowDayLabel(unknown('2026-11-03'), { ...coverage, syncedUntil: null }), '확인 불가')
  assert.equal(cashflowDayKnown(unknown('2026-11-03')), false)
  assert.equal(cashflowDayLabel({ date: '2026-11-04', inAmount: 0, outAmount: 0, netAmount: 0 }, coverage), '')
  assert.equal(cashflowDayLabel({ date: '2026-11-01', inAmount: 5, outAmount: 0, netAmount: 5 }, coverage), '')
})

test('모든 금융 상태를 안내하며 오류를 재연결 성공으로 바꾸지 않는다', () => {
  assert.match(cashflowConnectionNotice([]), /되어 있지/)
  assert.equal(cashflowConnectionNotice([{ status: 'CONNECTED' }]), '')
  for (const [status, message] of [['ERROR', '조회 오류'], ['EXPIRED', '인증 만료'], ['DISCONNECTED', '연동 해제']]) {
    assert.ok(cashflowConnectionNotice([{ status }]).includes(message))
  }
})

test('월 달력은 윤년의 모든 날짜를 포함하고 연도 경계를 이동한다', () => {
  const cells = cashflowMonthCells('2024-02')
  assert.equal(cells.length % 7, 0)
  assert.equal(cells.filter(Boolean).length, 29)
  assert.equal(cells[4], '2024-02-01')
  assert.equal(shiftCashflowMonth('2026-12', 1), '2027-01')
  assert.equal(shiftCashflowMonth('2026-01', -1), '2025-12')
  assert.equal(shiftCashflowMonth('0001-02', -1), '0001-01')
})

test('거래 시각과 수신 시각은 한국 시간으로 표시한다', () => {
  assert.equal(formatCashflowTime('2026-11-01T15:05:00Z'), '00:05')
  assert.equal(formatCashflowSyncedAt('2026-11-01T15:05:00Z'), '11월 2일 00:05 기준')
  assert.equal(formatCashflowSyncedAt(null), '수신 시각 확인 불가')
})
