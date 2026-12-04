import test from 'node:test'
import assert from 'node:assert/strict'
import { financeOriginNotice } from './financeOrigin.js'

test('명시적 시연 출처만 DEMO로 표시하고 미래 시연 날짜를 실제 은행 자료로 표현하지 않는다', () => {
  const notice = financeOriginNotice({ source: 'DEMO', demoThrough: '2026-12-31' })
  assert.match(notice, /예시 입출금 자료/)
  assert.match(notice, /실제 은행 거래·잔액과 달라요/)
  assert.match(notice, /2026-12-31/)
  assert.match(notice, /미래 날짜의 내역도 예시/)
  for (const value of [null, {}, { source: 'REAL' }, { source: 'STORED_UNVERIFIED', demoThrough: '2099-12-31' }]) {
    const stored = financeOriginNotice(value)
    assert.match(stored, /등록된 계좌의 입출금 기록/)
    assert.doesNotMatch(stored, /실시간|자동 수집 완료|예시|미래|2099/)
  }
})
