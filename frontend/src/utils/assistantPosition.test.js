import test from 'node:test'
import assert from 'node:assert/strict'
import { assistantBubblePosition } from './assistantPosition.js'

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

test('오른쪽 스크롤바가 있는 좁은 화면에도 말풍선과 그림자 여백을 확보한다', () => {
  const viewport = { width: 345, height: 800 }
  const mascot = { left: 257, top: 604, bottom: 704, width: 72 }
  const panel = assistantBubblePosition(mascot, 300, 320, viewport)
  assert.ok(panel.left >= 12)
  assert.ok(panel.left + 300 + 5 <= viewport.width)
  assert.ok(panel.tail >= 20 && panel.tail <= 280)
})

test('낮은 화면에서는 마스코트와 겹치더라도 목록 전체를 화면 안에 표시한다', () => {
  const viewport = { width: 568, height: 320 }
  const panel = assistantBubblePosition({ left: 480, top: 142, bottom: 224, width: 72 }, 300, 280, viewport)
  assert.equal(panel.side, 'overlap')
  assert.ok(panel.maxHeight >= 280)
  assert.ok(panel.top >= 12 && panel.top + 280 <= viewport.height - 12)
})

test('모바일 말풍선은 도우미에 가깝게 내리고 PC의 기존 간격은 유지한다', () => {
  const mascot = { left: 260, top: 560, bottom: 682, width: 84 }
  const mobile = assistantBubblePosition(mascot, 220, 150, { width: 360, height: 800 }, 6)
  const desktop = assistantBubblePosition(mascot, 204, 150, { width: 1280, height: 800 })
  assert.equal(mascot.top - (mobile.top + 150), 6)
  assert.equal(mascot.top - (desktop.top + 150), 16)
})
