import test from 'node:test'
import assert from 'node:assert/strict'
import { newId } from './id.js'

const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/

test('randomUUID 가 없는 http 환경에서도 UUID v4 모양의 서로 다른 id 를 만든다', () => {
  const original = Object.getOwnPropertyDescriptor(globalThis.crypto, 'randomUUID') ?? Object.getOwnPropertyDescriptor(Object.getPrototypeOf(globalThis.crypto), 'randomUUID')
  const proto = Object.getPrototypeOf(globalThis.crypto)
  Object.defineProperty(proto, 'randomUUID', { value: undefined, configurable: true, writable: true })
  try {
    const a = newId()
    const b = newId()
    assert.match(a, UUID_V4)
    assert.notEqual(a, b)
  } finally {
    Object.defineProperty(proto, 'randomUUID', original)
  }
})

test('randomUUID 가 있으면 그대로 쓴다', () => {
  assert.match(newId(), UUID_V4)
})
