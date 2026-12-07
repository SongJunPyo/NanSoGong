import test from 'node:test'
import assert from 'node:assert/strict'
import { calendarDaySummary } from './calendarModel.js'

const event = (startDate, endDate, type = 'EVENT') => ({ id: `${startDate}:${endDate}:${type}`, startDate, endDate, type })

test('전체 일정에서 공휴일·직접 등록·입고와 행사 건수를 구분한다', () => {
  const data = [event('2026-01-01', '2026-12-31'), event('2026-12-25', '2026-12-25'),
    event('2026-12-25', '2026-12-25', 'HOLIDAY'), event('2026-12-25', '2026-12-25', 'CUSTOM'), event('2026-12-25', '2026-12-25', 'DELIVERY')]
  const summary = calendarDaySummary(data)
  assert.equal(summary.holidays[0].type, 'HOLIDAY')
  assert.equal(summary.eventCount, 2)
  assert.equal(summary.deliveryCount, 1)
  assert.equal(summary.custom.length, 1)
})
