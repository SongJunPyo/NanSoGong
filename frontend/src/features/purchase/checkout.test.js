import test from 'node:test'
import assert from 'node:assert/strict'
import { expiresText, openCheckout } from './checkout.js'

test('주문서 링크는 http(s) 만 새 창(기본 브라우저)으로 연다', () => {
  const calls = []
  const open = (...args) => calls.push(args)
  assert.equal(openCheckout('https://mall.example/checkout/1', open), true)
  assert.deepEqual(calls[0], ['https://mall.example/checkout/1', '_blank', 'noopener,noreferrer'])
  assert.equal(openCheckout('javascript:alert(1)', open), false)
  assert.equal(openCheckout(null, open), false)
  assert.equal(calls.length, 1)
})

test('주문서 만료 문구', () => {
  const now = new Date('2026-12-06T06:00:00Z') // 15:00 KST
  assert.match(expiresText('2026-12-06T15:30:00+09:00', now), /3:30까지 결제해 주세요$/)
  assert.equal(expiresText('2026-12-06T14:00:00+09:00', now), null)
  assert.equal(expiresText('잘못된 값', now), null)
})
