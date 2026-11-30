import test from 'node:test'
import assert from 'node:assert/strict'
import { isRecPathDone, pendingRecItems, recPathItems } from './approval.js'

const rec = (approvedIds) => ({ items: [{ id: 'milk' }, { id: 'bean' }, { id: 'cup' }], approvedIds })

test('원두만 승인하면 우유 카드(?items=milk)는 그대로 남고 원두 카드만 끝난다', () => {
  const r = rec(['bean'])
  assert.equal(isRecPathDone('/orders/recommendation?items=milk', r), false)
  assert.equal(isRecPathDone('/orders/recommendation?items=bean', r), true)
  assert.deepEqual(pendingRecItems(r).map((it) => it.id), ['milk', 'cup'])
})

test('품목 지정이 없는 추천 주소는 모두 승인해야 끝난다', () => {
  assert.equal(isRecPathDone('/orders/recommendation', rec(['milk', 'bean'])), false)
  assert.equal(isRecPathDone('/orders/recommendation#basis', rec(['milk', 'bean', 'cup'])), true)
})

test('여러 품목을 가리키면 모두 승인해야 끝나고, 추천에 없는 품목만 가리키면 끝나지 않는다', () => {
  assert.equal(isRecPathDone('/orders/recommendation?items=milk,bean', rec(['milk'])), false)
  assert.equal(isRecPathDone('/orders/recommendation?items=milk,vanilla', rec(['milk'])), true)
  assert.equal(isRecPathDone('/orders/recommendation?items=vanilla', rec(['milk', 'bean', 'cup'])), false)
  assert.deepEqual(recPathItems('/orders/recommendation?items=milk,bean#basis'), ['milk', 'bean'])
  assert.equal(recPathItems('/orders/recommendation'), null)
})
