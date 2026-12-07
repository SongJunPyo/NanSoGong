import test from 'node:test'
import assert from 'node:assert/strict'
import { lockedScreen, unlockDestination } from './lock.js'

test('매출 · 매출 분석 · 쿠폰 관리 경로를 잠금 화면으로 나눈다', () => {
  assert.equal(lockedScreen('/sales'), 'SALES')
  assert.equal(lockedScreen('/sales/cashflow'), 'SALES')
  assert.equal(lockedScreen('/sales/calendar'), 'SALES')
  assert.equal(lockedScreen('/sales/costs'), 'SALES_ANALYSIS')
  assert.equal(lockedScreen('/sales/costs/12/edit'), 'SALES_ANALYSIS')
  assert.equal(lockedScreen('/sales/promotions'), 'COUPON')
  assert.equal(lockedScreen('/salesman'), null)
  assert.equal(lockedScreen('/settings/lock'), null)
  assert.equal(lockedScreen('/'), null)
})

test('잠금을 푼 뒤에는 잠긴 화면으로만 돌아간다', () => {
  assert.equal(unlockDestination('/sales/costs?month=2026-12'), '/sales/costs?month=2026-12')
  assert.equal(unlockDestination('//evil.example/sales'), '/')
  assert.equal(unlockDestination('https://evil.example'), '/')
  assert.equal(unlockDestination('/settings'), '/')
  assert.equal(unlockDestination(null), '/')
})
