const clamp = (value, min, max) => Math.min(max, Math.max(min, value))

/** 화면 크기가 달라져도 같은 상대 위치를 유지하며 화면 밖으로 나가지 않는다. */
export function validAssistantPosition(value) {
  return value && Number.isFinite(value.x) && Number.isFinite(value.y)
    && value.x >= 0 && value.x <= 1 && value.y >= 0 && value.y <= 1
    ? { x: value.x, y: value.y } : null
}

function bounds({ width, height, mascotWidth, mascotHeight }) {
  return { left: 12, top: 12, right: Math.max(12, width - mascotWidth - 12),
    bottom: Math.max(12, height - mascotHeight - (width < 1024 ? 96 : 16)) }
}

export function assistantPixels(position, frame) {
  const b = bounds(frame)
  return { left: b.left + position.x * (b.right - b.left), top: b.top + position.y * (b.bottom - b.top) }
}

export function assistantFraction({ left, top }, frame) {
  const b = bounds(frame)
  return { x: (clamp(left, b.left, b.right) - b.left) / (b.right - b.left || 1),
    y: (clamp(top, b.top, b.bottom) - b.top) / (b.bottom - b.top || 1) }
}

export function assistantBubblePosition(rect, width, height, viewport) {
  const above = rect.top - 24
  const below = viewport.height - rect.bottom - 24
  const side = above >= below ? 'above' : 'below'
  const maxHeight = Math.max(80, side === 'above' ? above : below)
  const actualHeight = Math.min(height, maxHeight)
  const left = clamp(rect.left + rect.width / 2 - width / 2, 12, Math.max(12, viewport.width - width - 12))
  return { left, top: side === 'above' ? Math.max(12, rect.top - actualHeight - 16) : rect.bottom + 16,
    maxHeight, side, tail: clamp(rect.left + rect.width / 2 - left, 20, width - 20) }
}
