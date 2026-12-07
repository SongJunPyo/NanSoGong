import { Dialog } from 'radix-ui'
import { Sparkles, X } from 'lucide-react'
import { useRef } from 'react'
import { DESKTOP_CLOSE_CLASS, HIDDEN_CLOSE_CLASS, useSheetSwipeClose } from '@/hooks/useSheetSwipeClose'

/** 매출 진단 전용 넓은 결과 창. 공통 입력용 Sheet의 크기는 바꾸지 않는다. 휴대폰에서는 위쪽(손잡이 · 제목)을 아래로 끌어 닫는다. */
export default function SalesDiagnosisSheet({ open, onOpenChange, description, navigation, contentKey, onSwipe, children }) {
  const swipe = useSheetSwipeClose(open, () => onOpenChange(false))
  const touchStart = useRef(null)
  const beginSwipe = (event) => {
    touchStart.current = null
    if (!onSwipe || event.touches.length !== 1 || event.target.closest('button, a, input, textarea, select, summary, svg, [role="slider"]')) return
    const touch = event.touches[0]
    touchStart.current = { x: touch.clientX, y: touch.clientY }
  }
  const finishSwipe = (event) => {
    const start = touchStart.current
    touchStart.current = null
    if (!start || event.changedTouches.length !== 1) return
    const touch = event.changedTouches[0]
    const dx = touch.clientX - start.x
    const dy = touch.clientY - start.y
    if (Math.abs(dx) >= 60 && Math.abs(dx) > Math.abs(dy) * 1.5) onSwipe?.(dx < 0 ? 1 : -1)
  }
  return <Dialog.Root open={open} onOpenChange={onOpenChange}>
    <Dialog.Portal>
      <Dialog.Overlay className="animate-fade-in fixed inset-0 z-[60] bg-black/45" />
      <Dialog.Content style={swipe.sheetStyle} className={`animate-sheet-in fixed inset-x-2 bottom-0 z-[60] flex max-h-[94dvh] flex-col rounded-t-[28px] bg-white pb-[env(safe-area-inset-bottom)] shadow-xl outline-none lg:animate-toast-top lg:inset-x-auto lg:top-1/2 lg:bottom-auto lg:left-1/2 lg:max-h-[92dvh] lg:w-[min(760px,calc(100vw-48px))] lg:-translate-x-1/2 lg:-translate-y-1/2 lg:rounded-[28px] ${navigation ? 'h-[90dvh]' : ''} ${swipe.sheetClassName}`}>
        <div {...swipe.handleProps}>
          <span aria-hidden="true" className="mx-auto mt-2 block h-1.5 w-12 rounded-full bg-[#d9dce2]" />
          <div className="px-4 pt-4 pb-2 sm:px-6 sm:pt-5 lg:pr-16">
            <Dialog.Title className="flex items-center gap-2 text-[21px] font-bold text-ink sm:text-2xl"><Sparkles size={25} aria-hidden="true" className="shrink-0 text-woori-blue" />AI 매출 진단</Dialog.Title>
            <Dialog.Description className="mt-2 text-[12px] leading-relaxed text-ink-sub sm:text-label">{description}</Dialog.Description>
          </div>
        </div>
        <Dialog.Close aria-label="AI 매출 진단 닫기" className={DESKTOP_CLOSE_CLASS}><X size={24} aria-hidden="true" /></Dialog.Close>
        <Dialog.Close className={HIDDEN_CLOSE_CLASS}>AI 매출 진단 닫기</Dialog.Close>
        {navigation && <div className="shrink-0 px-3 sm:px-6">{navigation}</div>}
        <div key={contentKey} onTouchStart={beginSwipe} onTouchEnd={finishSwipe} onTouchCancel={() => { touchStart.current = null }} className="min-h-0 flex-1 overflow-y-auto px-3 pt-1 pb-5 sm:px-6">{children}</div>
      </Dialog.Content>
    </Dialog.Portal>
  </Dialog.Root>
}
