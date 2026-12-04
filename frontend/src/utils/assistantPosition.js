const clamp = (value, min, max) => Math.min(max, Math.max(min, value))

export function assistantBubblePosition(rect, width, height, viewport, gap = 16) {
  const above = rect.top - gap - 8
  const below = viewport.height - rect.bottom - gap - 8
  const side = above >= below ? 'above' : 'below'
  const availableHeight = Math.max(80, side === 'above' ? above : below)
  // 낮은 화면에서는 마스코트와의 간격보다 목록 전체 표시를 우선한다.
  const overlap = height > availableHeight
  const maxHeight = overlap ? Math.max(80, viewport.height - 24) : availableHeight
  const actualHeight = Math.min(height, maxHeight)
  const left = clamp(rect.left + rect.width / 2 - width / 2, 12, Math.max(12, viewport.width - width - 12))
  const top = overlap ? clamp(rect.top - actualHeight - gap, 12, Math.max(12, viewport.height - actualHeight - 12))
    : side === 'above' ? Math.max(12, rect.top - actualHeight - gap) : rect.bottom + gap
  return { left, top, maxHeight, side: overlap ? 'overlap' : side, tail: clamp(rect.left + rect.width / 2 - left, 20, width - 20) }
}
