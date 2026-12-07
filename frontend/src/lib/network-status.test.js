import test from 'node:test'
import assert from 'node:assert/strict'
import { createNetworkStatus } from './network-status.js'

function fakeWindow(onLine) {
  const target = new EventTarget()
  const nav = { onLine }
  const set = (value) => {
    nav.onLine = value
    target.dispatchEvent(new Event(value ? 'online' : 'offline'))
  }
  return { target, nav, set }
}

test('연결 상태가 바뀌면 구독자에게 알리고 현재 값을 돌려준다', () => {
  const w = fakeWindow(true)
  const status = createNetworkStatus(w.target, w.nav)
  const seen = []
  const unsubscribe = status.subscribe(() => seen.push(status.getSnapshot()))

  w.set(false)
  w.set(true)
  assert.deepEqual(seen, [false, true])

  unsubscribe()
  w.set(false)
  assert.deepEqual(seen, [false, true])
  assert.equal(status.getSnapshot(), false)
})

test('navigator 가 없으면 연결된 것으로 본다', () => {
  const status = createNetworkStatus(undefined, undefined)
  assert.equal(status.getSnapshot(), true)
  assert.doesNotThrow(() => status.subscribe(() => {})())
})
