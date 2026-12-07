import { useRef, useState } from 'react'
import { Dialog } from 'radix-ui'
import { Sparkles } from 'lucide-react'

// 손잡이 · 제목 줄을 이만큼 끌어내리거나, 빠르게 튕겨 내리면 닫는다
const CLOSE_DISTANCE = 120
const FLICK_DISTANCE = 40
const FLICK_SPEED = 0.5   // px/ms

/**
 * 쿠폰 추천과 같은 배치로 신메뉴 추천 진행·결과를 표시한다.
 * 휴대폰에서는 위쪽(손잡이 · 제목)을 아래로 끌어 닫는다. PC 가운데 창은 바깥을 누르거나 Esc 로 닫는다.
 */
export default function MenuRecommendationSheet({ open, onOpenChange, onCloseAutoFocus, children }) {
  const [dragY, setDragY] = useState(0)
  const [dragging, setDragging] = useState(false)
  const drag = useRef(null)
  const [wasOpen, setWasOpen] = useState(open)
  if (open !== wasOpen) {
    setWasOpen(open)
    if (open) setDragY(0)
  }
  const begin = (event) => {
    if ((event.pointerType === 'mouse' && event.button !== 0) || window.matchMedia?.('(min-width: 1024px)').matches) return
    drag.current = { id: event.pointerId, y: event.clientY, at: performance.now() }
    setDragging(true)
    event.currentTarget.setPointerCapture(event.pointerId)
  }
  const move = (event) => {
    if (drag.current?.id !== event.pointerId) return
    setDragY(Math.max(0, event.clientY - drag.current.y))
  }
  const finish = (event, canceled = false) => {
    const current = drag.current
    if (current?.id !== event.pointerId) return
    drag.current = null
    setDragging(false)
    const distance = Math.max(0, event.clientY - current.y)
    const speed = distance / Math.max(1, performance.now() - current.at)
    if (!canceled && (distance > CLOSE_DISTANCE || (distance > FLICK_DISTANCE && speed > FLICK_SPEED))) onOpenChange(false)
    else setDragY(0)
  }

  return <Dialog.Root open={open} onOpenChange={onOpenChange}>
    <Dialog.Portal>
      <Dialog.Overlay className="animate-fade-in fixed inset-0 z-[60] bg-black/45" />
      <Dialog.Content onCloseAutoFocus={onCloseAutoFocus} style={dragY ? { transform: `translateY(${dragY}px)` } : undefined} className={`animate-sheet-in fixed inset-x-2 bottom-0 z-[60] flex max-h-[94dvh] flex-col rounded-t-[28px] bg-white pb-[env(safe-area-inset-bottom)] shadow-xl outline-none lg:animate-toast-top lg:inset-x-auto lg:top-1/2 lg:bottom-auto lg:left-1/2 lg:max-h-[92dvh] lg:w-[min(760px,calc(100vw-48px))] lg:-translate-x-1/2 lg:-translate-y-1/2 lg:rounded-[28px] ${dragging ? '' : 'transition-transform duration-200'}`}>
        <div onPointerDown={begin} onPointerMove={move} onPointerUp={(event) => finish(event)} onPointerCancel={(event) => finish(event, true)}
          className="shrink-0 cursor-grab touch-none select-none active:cursor-grabbing lg:cursor-auto">
          <span aria-hidden="true" className="mx-auto mt-2 block h-1.5 w-12 rounded-full bg-[#d9dce2]" />
          <div className="px-4 pt-4 pb-2 sm:px-6 sm:pt-5">
            <Dialog.Title className="flex items-center gap-2 text-[21px] font-bold text-ink sm:text-2xl"><Sparkles size={25} aria-hidden="true" className="shrink-0 text-woori-blue" />AI 신메뉴 추천</Dialog.Title>
            <Dialog.Description className="mt-2 text-[12px] leading-relaxed text-ink-sub sm:text-label">선택한 메뉴 종류와 요청에 맞춰 신메뉴와 레시피 초안을 추천해요.</Dialog.Description>
          </div>
        </div>
        {/* 화면에 보이는 닫기 버튼 대신 아래로 끌어 닫는다. 화면 읽기 · 키보드 사용자는 이 버튼으로 닫는다 */}
        <Dialog.Close className="sr-only focus:not-sr-only focus:absolute focus:top-3 focus:right-4 focus:rounded-lg focus:bg-white focus:px-3 focus:py-2 focus:text-caption focus:font-bold focus:text-ink">AI 신메뉴 추천 닫기</Dialog.Close>
        <div className="min-h-0 flex-1 overflow-y-auto px-3 pt-1 pb-5 sm:px-6">{children}</div>
      </Dialog.Content>
    </Dialog.Portal>
  </Dialog.Root>
}
