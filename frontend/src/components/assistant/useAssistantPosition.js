import { useLayoutEffect, useRef } from 'react'
import { assistantBubblePosition } from '@/utils/assistantPosition'

export default function useAssistantPosition(open, enabled) {
  const root = useRef(null)
  const bubble = useRef(null)

  useLayoutEffect(() => {
    if (!open || !root.current || !bubble.current) return
    const panel = bubble.current
    const place = () => {
      const rect = root.current?.getBoundingClientRect()
      if (!rect) return
      const frame = document.querySelector('.mobile-app-frame')?.getBoundingClientRect()
      const offset = frame?.left ?? 0
      const viewport = { width: frame?.width ?? document.documentElement.clientWidth, height: document.documentElement.clientHeight }
      const anchor = { left: rect.left - offset, top: rect.top, bottom: rect.bottom, width: rect.width }
      const next = assistantBubblePosition(anchor, panel.offsetWidth, panel.scrollHeight, viewport, 6)
      Object.assign(panel.style, { left: `${next.left + offset}px`, top: `${next.top}px`, right: 'auto', bottom: 'auto', maxHeight: `${next.maxHeight}px` })
      panel.style.setProperty('--assistant-tail', `${next.tail}px`)
      panel.dataset.side = next.side
    }
    place()
    const observer = new ResizeObserver(place)
    observer.observe(root.current)
    observer.observe(panel)
    observer.observe(document.documentElement)
    window.addEventListener('resize', place)
    return () => { observer.disconnect(); window.removeEventListener('resize', place) }
  }, [open, enabled])

  return { root, bubble }
}
