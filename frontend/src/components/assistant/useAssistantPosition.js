import { useLayoutEffect, useRef } from 'react'
import { useLocation } from 'react-router-dom'
import { useAiAssistantStore } from '@/store/useAiAssistantStore'
import { assistantBubblePosition } from '@/utils/assistantPosition'

const clamp = (value, min, max) => Math.min(max, Math.max(min, value))

function movementBounds(element) {
  const viewport = window.visualViewport
  const frame = document.querySelector('.mobile-app-frame')?.getBoundingClientRect()
  const screen = document.querySelector('[data-screen-scroll]')?.getBoundingClientRect()
  const style = getComputedStyle(element)
  const safeLeft = parseFloat(style.getPropertyValue('--assistant-safe-left')) || 0
  const safeRight = parseFloat(style.getPropertyValue('--assistant-safe-right')) || 0
  const viewportTop = viewport?.offsetTop ?? 0
  const viewportBottom = viewportTop + (viewport?.height ?? document.documentElement.clientHeight)
  const frameLeft = Math.max(0, frame?.left ?? 0)
  const frameRight = Math.min(document.documentElement.clientWidth, frame?.right ?? document.documentElement.clientWidth)
  const top = Math.max(viewportTop, screen?.top ?? 60) + 8
  const bottom = Math.max(top, Math.min(viewportBottom, screen?.bottom ?? viewportBottom) - element.offsetHeight - 8)
  const left = frameLeft + safeLeft
  return { left, right: Math.max(left, frameRight - safeRight - element.offsetWidth), top, bottom,
    frameLeft, frameWidth: frameRight - frameLeft, contentBottom: bottom + element.offsetHeight + 8 }
}

function dockPoint(bounds, dock) {
  return { left: dock.side === 'left' ? bounds.left : bounds.right, top: bounds.top + dock.ratio * (bounds.bottom - bounds.top) }
}

function applyPoint(element, point, side) {
  Object.assign(element.style, { left: `${point.left}px`, top: `${point.top}px`, right: 'auto', bottom: 'auto' })
  element.dataset.dock = side
}

/** 앱 테두리·헤더·탭 안으로 제한하고 놓을 때 가장자리에 붙여 기기 선호로 저장한다. */
export default function useAssistantPosition(open, enabled, onDragStart) {
  const { key: locationKey } = useLocation()
  const root = useRef(null)
  const bubble = useRef(null)
  const drag = useRef(null)
  const suppressClick = useRef(false)
  const dock = useAiAssistantStore((state) => state.assistantDock)
  const saveDock = useAiAssistantStore((state) => state.setAssistantDock)

  useLayoutEffect(() => {
    if (!enabled || !root.current) { drag.current = null; return }
    const element = root.current
    const place = () => {
      const bounds = movementBounds(element)
      const moving = drag.current?.moved ? drag.current : null
      const point = moving ? { left: clamp(moving.point.left, bounds.left, bounds.right), top: clamp(moving.point.top, bounds.top, bounds.bottom) } : dockPoint(bounds, dock)
      applyPoint(element, point, moving?.side ?? dock.side)
      element.dataset.dragging = String(Boolean(moving))
      if (!open || !bubble.current || moving) return
      const panel = bubble.current
      panel.style.width = `${Math.max(0, Math.min(220, bounds.frameWidth - 24))}px`
      const panelStyle = getComputedStyle(panel)
      const header = panel.querySelector('.assistant-header')
      const body = panel.querySelector('.assistant-feature-list, .assistant-guidance-content')
      const height = (header?.offsetHeight ?? 0) + (header ? parseFloat(getComputedStyle(header).marginBottom) || 0 : 0)
        + (body?.scrollHeight ?? 0) + (parseFloat(panelStyle.paddingTop) || 0) + (parseFloat(panelStyle.paddingBottom) || 0) + 2
      const rect = element.getBoundingClientRect()
      const anchor = { left: rect.left - bounds.frameLeft, top: rect.top - bounds.top, bottom: rect.bottom - bounds.top, width: rect.width }
      const next = assistantBubblePosition(anchor, panel.offsetWidth, height,
        { width: bounds.frameWidth, height: bounds.contentBottom - bounds.top }, 10)
      Object.assign(panel.style, { left: `${next.left + bounds.frameLeft}px`, top: `${next.top + bounds.top}px`, right: 'auto', bottom: 'auto', maxHeight: `${next.maxHeight}px` })
      panel.style.setProperty('--assistant-tail', `${next.tail}px`)
      panel.dataset.side = next.side
    }
    place()
    const observer = new ResizeObserver(place)
    observer.observe(element)
    observer.observe(document.documentElement)
    const frame = document.querySelector('.mobile-app-frame')
    let screen = document.querySelector('[data-screen-scroll]')
    if (frame) observer.observe(frame)
    if (screen) observer.observe(screen)
    if (bubble.current) observer.observe(bubble.current)
    // 지연 로딩 화면은 경로 변경 뒤 본문이 생긴다. 이전 main 대신 새 본문을 관찰한다.
    const screenObserver = new MutationObserver(() => {
      const next = document.querySelector('[data-screen-scroll]')
      if (next === screen) return
      if (screen) observer.unobserve(screen)
      screen = next
      if (screen) observer.observe(screen)
      place()
    })
    screenObserver.observe(frame ?? document.body, { childList: true, subtree: true })
    window.addEventListener('resize', place)
    window.visualViewport?.addEventListener('resize', place)
    window.visualViewport?.addEventListener('scroll', place)
    return () => {
      observer.disconnect()
      screenObserver.disconnect()
      window.removeEventListener('resize', place)
      window.visualViewport?.removeEventListener('resize', place)
      window.visualViewport?.removeEventListener('scroll', place)
    }
  }, [open, enabled, dock, locationKey])

  const start = (event) => {
    if (!enabled || !event.isPrimary || event.button !== 0 || !root.current || drag.current) return
    const rect = root.current.getBoundingClientRect()
    suppressClick.current = false
    drag.current = { id: event.pointerId, x: event.clientX, y: event.clientY,
      offsetX: event.clientX - rect.left, offsetY: event.clientY - rect.top,
      side: dock.side, origin: dock, moved: false, point: { left: rect.left, top: rect.top } }
    event.currentTarget.setPointerCapture(event.pointerId)
  }
  const move = (event) => {
    const current = drag.current
    if (!current || current.id !== event.pointerId || !root.current) return
    if (!current.moved && Math.hypot(event.clientX - current.x, event.clientY - current.y) < 6) return
    if (!current.moved) {
      current.moved = true
      onDragStart()
    }
    const element = root.current
    const bounds = movementBounds(element)
    current.point = { left: clamp(event.clientX - current.offsetX, bounds.left, bounds.right), top: clamp(event.clientY - current.offsetY, bounds.top, bounds.bottom) }
    current.side = current.point.left + element.offsetWidth / 2 < bounds.frameLeft + bounds.frameWidth / 2 ? 'left' : 'right'
    element.dataset.dragging = 'true'
    applyPoint(element, current.point, current.side)
  }
  const finish = (event, canceled = false) => {
    const current = drag.current
    if (!current || current.id !== event.pointerId) return
    drag.current = null
    if (root.current) {
      const element = root.current
      const bounds = movementBounds(element)
      const ratio = bounds.bottom > bounds.top ? clamp((current.point.top - bounds.top) / (bounds.bottom - bounds.top), 0, 1) : dock.ratio
      const next = canceled || !current.moved ? current.origin : { side: current.side, ratio }
      element.dataset.dragging = 'false'
      applyPoint(element, dockPoint(bounds, next), next.side)
      if (current.moved && !canceled) saveDock(next)
    }
    suppressClick.current = current.moved
    if (event.currentTarget.hasPointerCapture(event.pointerId)) event.currentTarget.releasePointerCapture(event.pointerId)
  }
  const keyMove = (event) => {
    if (!root.current || !['ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return
    event.preventDefault()
    const bounds = movementBounds(root.current)
    const step = 20 / Math.max(1, bounds.bottom - bounds.top)
    const side = event.key === 'ArrowLeft' ? 'left' : event.key === 'ArrowRight' ? 'right' : dock.side
    const ratio = event.key === 'Home' ? 0 : event.key === 'End' ? 1 : dock.ratio + (event.key === 'ArrowUp' ? -step : event.key === 'ArrowDown' ? step : 0)
    onDragStart()
    saveDock({ side, ratio: clamp(ratio, 0, 1) })
  }
  const consumeDragClick = (event) => {
    const skip = suppressClick.current && event.detail !== 0
    suppressClick.current = false
    if (skip) { event.preventDefault(); event.stopPropagation() }
    return skip
  }

  return { root, bubble, dockSide: dock.side, consumeDragClick,
    dragHandlers: { onPointerDown: start, onPointerMove: move, onPointerUp: finish,
      onPointerCancel: (event) => finish(event, true), onLostPointerCapture: (event) => finish(event, true), onKeyDown: keyMove } }
}
