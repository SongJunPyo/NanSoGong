import { Dialog } from 'radix-ui'
import { Sparkles, X } from 'lucide-react'
import { DESKTOP_CLOSE_CLASS, HIDDEN_CLOSE_CLASS, useSheetSwipeClose } from '@/hooks/useSheetSwipeClose'

/**
 * 쿠폰 추천과 같은 배치로 신메뉴 추천 진행·결과를 표시한다.
 * 휴대폰에서는 위쪽(손잡이 · 제목)을 아래로 끌어 닫는다. PC 가운데 창은 X 버튼 · 바깥 클릭 · Esc 로 닫는다.
 */
export default function MenuRecommendationSheet({ open, onOpenChange, onCloseAutoFocus, children }) {
  const swipe = useSheetSwipeClose(open, () => onOpenChange(false))
  return <Dialog.Root open={open} onOpenChange={onOpenChange}>
    <Dialog.Portal>
      <Dialog.Overlay className="animate-fade-in fixed inset-0 z-[60] bg-black/45" />
      <Dialog.Content onCloseAutoFocus={onCloseAutoFocus} style={swipe.sheetStyle} className={`animate-sheet-in fixed inset-x-2 bottom-0 z-[60] flex max-h-[94dvh] flex-col rounded-t-[28px] bg-white pb-[env(safe-area-inset-bottom)] shadow-xl outline-none lg:animate-toast-top lg:inset-x-auto lg:top-1/2 lg:bottom-auto lg:left-1/2 lg:max-h-[92dvh] lg:w-[min(760px,calc(100vw-48px))] lg:-translate-x-1/2 lg:-translate-y-1/2 lg:rounded-[28px] ${swipe.sheetClassName}`}>
        <div {...swipe.handleProps}>
          <span aria-hidden="true" className="mx-auto mt-2 block h-1.5 w-12 rounded-full bg-[#d9dce2]" />
          <div className="px-4 pt-4 pb-2 sm:px-6 sm:pt-5 lg:pr-16">
            <Dialog.Title className="flex items-center gap-2 text-[21px] font-bold text-ink sm:text-2xl"><Sparkles size={25} aria-hidden="true" className="shrink-0 text-woori-blue" />AI 신메뉴 추천</Dialog.Title>
            <Dialog.Description className="mt-2 text-[12px] leading-relaxed text-ink-sub sm:text-label">선택한 메뉴 종류와 요청에 맞춰 신메뉴와 레시피 초안을 추천해요.</Dialog.Description>
          </div>
        </div>
        <Dialog.Close aria-label="AI 신메뉴 추천 닫기" className={DESKTOP_CLOSE_CLASS}><X size={24} aria-hidden="true" /></Dialog.Close>
        <Dialog.Close className={HIDDEN_CLOSE_CLASS}>AI 신메뉴 추천 닫기</Dialog.Close>
        <div className="min-h-0 flex-1 overflow-y-auto px-3 pt-1 pb-5 sm:px-6">{children}</div>
      </Dialog.Content>
    </Dialog.Portal>
  </Dialog.Root>
}
