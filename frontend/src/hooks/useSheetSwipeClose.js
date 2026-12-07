import { useRef, useState } from 'react'

// 손잡이 · 제목 줄을 이만큼 끌어내리거나, 빠르게 튕겨 내리면 닫는다
const CLOSE_DISTANCE = 120
const FLICK_DISTANCE = 40
const FLICK_SPEED = 0.5   // px/ms

/**
 * AI 추천 팝업(아래에서 올라오는 창)을 아래로 끌어 닫는다. 휴대폰에서만 (PC 가운데 창은 바깥 클릭 · Esc).
 * handleProps 는 손잡이 · 제목 줄에, sheetStyle · sheetClassName 은 Dialog.Content 에 붙인다.
 */
export function useSheetSwipeClose(open, onClose) {
  const [dragY, setDragY] = useState(0)
  const [dragging, setDragging] = useState(false)
  const drag = useRef(null)
  const [wasOpen, setWasOpen] = useState(open)
  if (open !== wasOpen) {
    setWasOpen(open)
    if (open) setDragY(0)
  }
  const finish = (event, canceled) => {
    const current = drag.current
    if (current?.id !== event.pointerId) return
    drag.current = null
    setDragging(false)
    const distance = Math.max(0, event.clientY - current.y)
    const speed = distance / Math.max(1, performance.now() - current.at)
    if (!canceled && (distance > CLOSE_DISTANCE || (distance > FLICK_DISTANCE && speed > FLICK_SPEED))) onClose()
    else setDragY(0)
  }
  return {
    sheetStyle: dragY ? { transform: `translateY(${dragY}px)` } : undefined,
    sheetClassName: dragging ? '' : 'transition-transform duration-200',
    handleProps: {
      className: 'shrink-0 cursor-grab touch-none select-none active:cursor-grabbing lg:cursor-auto',
      onPointerDown: (event) => {
        if ((event.pointerType === 'mouse' && event.button !== 0) || window.matchMedia?.('(min-width: 1024px)').matches) return
        drag.current = { id: event.pointerId, y: event.clientY, at: performance.now() }
        setDragging(true)
        event.currentTarget.setPointerCapture(event.pointerId)
      },
      onPointerMove: (event) => {
        if (drag.current?.id !== event.pointerId) return
        setDragY(Math.max(0, event.clientY - drag.current.y))
      },
      onPointerUp: (event) => finish(event, false),
      onPointerCancel: (event) => finish(event, true),
    },
  }
}

/** 화면에 보이는 닫기 버튼 대신 끌어 닫는다. 화면 읽기 · 키보드 사용자는 이 숨은 버튼으로 닫는다 (Dialog.Close 의 className) */
export const HIDDEN_CLOSE_CLASS = 'sr-only focus:not-sr-only focus:absolute focus:top-3 focus:right-4 focus:rounded-lg focus:bg-white focus:px-3 focus:py-2 focus:text-caption focus:font-bold focus:text-ink'
