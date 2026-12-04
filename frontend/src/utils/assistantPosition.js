const clamp = (value, min, max) => Math.min(max, Math.max(min, value))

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
