import test from 'node:test'
import assert from 'node:assert/strict'
import { calendarDaySummary, eventDuration, filterCalendarEvents } from './calendarModel.js'

const event = (startDate, endDate, type = 'EVENT') => ({ id: `${startDate}:${endDate}:${type}`, startDate, endDate, type })

test('행사 원래 기간의 양 끝을 포함해 당일/7일/8일/장기를 분류한다', () => {
  assert.equal(eventDuration(event('2026-12-25', '2026-12-25')), 'DAY')
  assert.equal(eventDuration(event('2026-12-25', '2026-12-31')), 'SHORT')
  assert.equal(eventDuration(event('2026-12-24', '2026-12-31')), 'LONG')
  assert.equal(eventDuration(event('2026-01-01', '2026-12-31')), 'LONG')
  assert.equal(eventDuration(event('2024-02-26', '2024-03-03')), 'SHORT')
})

test('행사 기간을 골라도 공휴일·직접 등록·입고는 사라지지 않는다', () => {
  const data = [event('2026-01-01', '2026-12-31'), event('2026-12-25', '2026-12-25'),
    event('2026-12-25', '2026-12-25', 'HOLIDAY'), event('2026-12-25', '2026-12-25', 'CUSTOM'), event('2026-12-25', '2026-12-25', 'DELIVERY')]
  assert.equal(filterCalendarEvents(data, 'DAY').length, 4)
  assert.equal(filterCalendarEvents(data, 'SHORT').length, 3)
  assert.equal(filterCalendarEvents(data, 'LONG').length, 4)
  const summary = calendarDaySummary(data)
  assert.equal(summary.holidays[0].type, 'HOLIDAY')
  assert.equal(summary.eventCount, 2)
  assert.equal(summary.deliveryCount, 1)
  assert.equal(summary.custom.length, 1)
})
