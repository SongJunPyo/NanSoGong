import test from 'node:test'
import assert from 'node:assert/strict'
import { assistantPixels, assistantFraction, assistantBubblePosition } from './assistantPosition.js'

test('PC·모바일 이동은 화면과 하단 메뉴 안쪽으로 제한된다', () => {
  for (const frame of [{ width: 360, height: 800, mascotWidth: 72, mascotHeight: 100 },
    { width: 1440, height: 900, mascotWidth: 104, mascotHeight: 148 }]) {
    assert.deepEqual(assistantFraction({ left: -100, top: -100 }, frame), { x: 0, y: 0 })
    const position = assistantFraction({ left: 10000, top: 10000 }, frame)
    assert.deepEqual(position, { x: 1, y: 1 })
    const pixels = assistantPixels(position, frame)
    assert.ok(pixels.left + frame.mascotWidth <= frame.width - 12)
    assert.ok(pixels.top + frame.mascotHeight <= frame.height - (frame.width < 1024 ? 96 : 16))
  }
})

test('화면 축소·회전 후에도 저장한 위치를 화면 안에 복원한다', () => {
  for (const frame of [{ width: 320, height: 568, mascotWidth: 72, mascotHeight: 100 },
    { width: 568, height: 320, mascotWidth: 72, mascotHeight: 80 }]) {
    const pixels = assistantPixels({ x: 0.9, y: 0.8 }, frame)
    assert.ok(pixels.left >= 12 && pixels.left + frame.mascotWidth <= frame.width)
    assert.ok(pixels.top >= 12 && pixels.top + frame.mascotHeight <= frame.height - 96)
  }
})

test('말풍선은 가장자리에서 잘리지 않고 마스코트 위·아래 여유 공간을 따른다', () => {
  const viewport = { width: 360, height: 800 }
  for (const left of [12, 276]) {
    const below = assistantBubblePosition({ left, top: 12, bottom: 112, width: 72 }, 300, 450, viewport)
    assert.equal(below.side, 'below')
    assert.ok(below.left >= 12 && below.left + 300 <= viewport.width - 12)
    const above = assistantBubblePosition({ left, top: 604, bottom: 704, width: 72 }, 300, 450, viewport)
    assert.equal(above.side, 'above')
    assert.ok(above.top >= 12 && above.top + 450 < 604)
  }
})
