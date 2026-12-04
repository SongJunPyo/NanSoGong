import { useLayoutEffect, useRef, useState } from 'react'
import { useAiAssistantStore } from '@/store/useAiAssistantStore'
import { assistantBubblePosition, assistantFraction, assistantPixels } from '@/utils/assistantPosition'

export default function useAssistantPosition(open, onDrag, enabled) {
  const root = useRef(null)
  const bubble = useRef(null)
  const savedPosition = useAiAssistantStore((state) => state.assistantPosition)
  const savePosition = useAiAssistantStore((state) => state.setAssistantPosition)
  const [frame, setFrame] = useState(null)
  const [movingPosition, setMovingPosition] = useState(null)
  const drag = useRef(null)
  const suppressClick = useRef(false)
  const position = movingPosition ?? savedPosition
  const canMove = Boolean(frame && frame.width < 1024)
  const pixels = position && canMove ? assistantPixels(position, frame) : null

  useLayoutEffect(() => {
    const measure = () => {
      const rect = root.current?.getBoundingClientRect()
      if (rect) setFrame({ width: window.innerWidth, height: window.innerHeight, mascotWidth: rect.width, mascotHeight: rect.height })
    }
    measure()
    const observer = new ResizeObserver(measure)
    if (root.current) observer.observe(root.current)
    window.addEventListener('resize', measure)
    return () => { observer.disconnect(); window.removeEventListener('resize', measure) }
  }, [root, enabled])

  useLayoutEffect(() => {
    if (!open || !frame || !bubble.current) return
    const panel = bubble.current
    const place = () => {
      const rect = root.current?.getBoundingClientRect()
      if (!rect) return
      const next = assistantBubblePosition(rect, panel.offsetWidth, panel.scrollHeight, frame)
      Object.assign(panel.style, { left: `${next.left}px`, top: `${next.top}px`, right: 'auto', bottom: 'auto', maxHeight: `${next.maxHeight}px` })
      panel.style.setProperty('--assistant-tail', `${next.tail}px`)
      panel.dataset.side = next.side
    }
    place()
    const observer = new ResizeObserver(place)
    observer.observe(panel)
    return () => observer.disconnect()
  }, [root, bubble, open, frame, position])

  const finish = (event, canceled = false) => {
    if (drag.current?.id !== event.pointerId) return
    if (canMove && drag.current.moved && drag.current.position) savePosition(drag.current.position)
    suppressClick.current = !canceled && drag.current.moved
    drag.current = null
    setMovingPosition(null)
  }

  return {
    root, bubble, canMove,
    style: pixels ? { left: pixels.left, top: pixels.top, right: 'auto', bottom: 'auto' } : undefined,
    dragging: canMove && Boolean(movingPosition),
    consumeDragClick: () => { const dragged = suppressClick.current; suppressClick.current = false; return dragged },
    events: {
      onPointerDown: (event) => {
        if (!canMove || !event.isPrimary || event.button !== 0) return
        const rect = root.current.getBoundingClientRect()
        suppressClick.current = false
        drag.current = { id: event.pointerId, x: event.clientX, y: event.clientY, left: rect.left, top: rect.top, moved: false }
        event.currentTarget.setPointerCapture(event.pointerId)
      },
      onPointerMove: (event) => {
        const start = drag.current
        if (!canMove || !start || start.id !== event.pointerId) return
        const dx = event.clientX - start.x, dy = event.clientY - start.y
        if (!start.moved && Math.hypot(dx, dy) < 6) return
        if (!start.moved) { start.moved = true; onDrag() }
        start.position = assistantFraction({ left: start.left + dx, top: start.top + dy }, frame)
        setMovingPosition(start.position)
      },
      onPointerUp: (event) => finish(event),
      onPointerCancel: (event) => finish(event, true),
      onLostPointerCapture: (event) => finish(event, true),
      onKeyDown: (event) => {
        const delta = { ArrowLeft: [-16, 0], ArrowRight: [16, 0], ArrowUp: [0, -16], ArrowDown: [0, 16] }[event.key]
        if (!canMove || !event.altKey || !delta) return
        event.preventDefault()
        const rect = root.current.getBoundingClientRect()
        savePosition(assistantFraction({ left: rect.left + delta[0], top: rect.top + delta[1] }, frame))
      },
    },
  }
}
