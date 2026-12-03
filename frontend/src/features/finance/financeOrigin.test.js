import test from 'node:test'
import assert from 'node:assert/strict'
import { financeOriginNotice } from './financeOrigin.js'

test('명시적 시연 출처만 DEMO로 표시하고 미래 시연 날짜를 실제 은행 자료로 표현하지 않는다', () => {
  const notice = financeOriginNotice({ source: 'DEMO', demoThrough: '2026-12-31' })
  assert.match(notice, /미래 날짜도 예시/)
  assert.match(notice, /2026-12-31/)
  for (const value of [null, {}, { source: 'REAL' }, { source: 'STORED_UNVERIFIED' }]) assert.match(financeOriginNotice(value), /확인하지 못했어요/)
})
