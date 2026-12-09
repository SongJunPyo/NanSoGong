import test from 'node:test'
import assert from 'node:assert/strict'
import { formatLockDeviceDate, lockedScreen, unlockDestination } from './lock.js'

test('재고 · 메뉴 · 금융 · 쿠폰 탭 경로를 잠금 화면으로 나눈다', () => {
  assert.equal(lockedScreen('/inventory'), 'INVENTORY')
  assert.equal(lockedScreen('/inventory/items/3'), 'INVENTORY')
  assert.equal(lockedScreen('/orders/queue'), 'INVENTORY')
  assert.equal(lockedScreen('/receiving'), 'INVENTORY')
  assert.equal(lockedScreen('/corrections/5'), 'INVENTORY')
  assert.equal(lockedScreen('/menu/analysis'), 'MENU')
  assert.equal(lockedScreen('/finance'), 'FINANCE')
  assert.equal(lockedScreen('/finance/funds'), 'FINANCE')
  assert.equal(lockedScreen('/sales/costs/12/edit'), 'FINANCE')
  assert.equal(lockedScreen('/benefits'), 'COUPON')
  assert.equal(lockedScreen('/promotions/7'), 'COUPON')
  assert.equal(lockedScreen('/sales/promotions'), 'COUPON')
  assert.equal(lockedScreen('/salesman'), null)
  assert.equal(lockedScreen('/settings/lock'), null)
  assert.equal(lockedScreen('/lock'), null)
  assert.equal(lockedScreen('/'), null)
})

test('잠금을 푼 뒤에는 잠긴 화면으로만 돌아간다', () => {
  assert.equal(unlockDestination('/sales/costs?month=2026-12'), '/sales/costs?month=2026-12')
  assert.equal(unlockDestination('/finance#ai-sales-analysis'), '/finance#ai-sales-analysis')
  assert.equal(unlockDestination('//evil.example/sales'), '/')
  assert.equal(unlockDestination('https://evil.example'), '/')
  assert.equal(unlockDestination('/settings'), '/')
  assert.equal(unlockDestination(null), '/')
})

test('기기 목록 날짜는 한국 시간 날짜로 보여 준다', () => {
  assert.equal(formatLockDeviceDate('2026-12-06T15:30:00Z'), '2026.12.07')
  assert.equal(formatLockDeviceDate('2026-12-07T01:00:00Z'), '2026.12.07')
  assert.equal(formatLockDeviceDate(null), null)
  assert.equal(formatLockDeviceDate('not-a-date'), null)
})
