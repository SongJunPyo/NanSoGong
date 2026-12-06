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
      // innerWidth에는 세로 스크롤바가 포함된다. 실제 표시 영역 안에 테두리·그림자 여백을 남긴다.
      const viewport = { width: document.documentElement.clientWidth, height: document.documentElement.clientHeight }
      const gap = window.matchMedia('(max-width: 1023px)').matches ? 6 : 16
      const next = assistantBubblePosition(rect, panel.offsetWidth, panel.scrollHeight, viewport, gap)
      Object.assign(panel.style, { left: `${next.left}px`, top: `${next.top}px`, right: 'auto', bottom: 'auto', maxHeight: `${next.maxHeight}px` })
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
