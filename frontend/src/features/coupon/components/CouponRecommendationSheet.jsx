import { Dialog } from 'radix-ui'
import { Sparkles, X } from 'lucide-react'

/** 매출 진단과 같은 크기·배치의 쿠폰 추천 진행 창. */
export default function CouponRecommendationSheet({ open, onOpenChange, onCloseAutoFocus, completed = false, contentKey, children }) {
  return <Dialog.Root open={open} onOpenChange={onOpenChange}>
    <Dialog.Portal>
      <Dialog.Overlay className="animate-fade-in fixed inset-0 z-[60] bg-black/45" />
      <Dialog.Content onCloseAutoFocus={onCloseAutoFocus} className="animate-sheet-in fixed inset-x-2 bottom-0 z-[60] flex max-h-[94dvh] flex-col rounded-t-[28px] bg-white pb-[env(safe-area-inset-bottom)] shadow-xl outline-none lg:animate-toast-top lg:inset-x-auto lg:top-1/2 lg:bottom-auto lg:left-1/2 lg:max-h-[92dvh] lg:w-[min(760px,calc(100vw-48px))] lg:-translate-x-1/2 lg:-translate-y-1/2 lg:rounded-[28px]">
        <span aria-hidden="true" className="mx-auto mt-2 h-1.5 w-12 shrink-0 rounded-full bg-[#d9dce2]" />
        <div className="flex shrink-0 items-start gap-2 px-4 pt-4 pb-2 sm:px-6 sm:pt-5">
          <div className="min-w-0 flex-1">
            <Dialog.Title className="flex items-center gap-2 text-[21px] font-bold text-ink sm:text-2xl"><Sparkles size={25} aria-hidden="true" className="shrink-0 text-woori-blue" />AI 쿠폰 추천</Dialog.Title>
            <Dialog.Description className={completed ? 'sr-only' : 'mt-2 text-[12px] leading-relaxed text-ink-sub sm:text-label'}>{completed ? 'AI 쿠폰 추천 결과를 확인해 주세요.' : '매출·원가·운영 설정을 분석해 우리 매장에 맞는 쿠폰을 추천해 드릴게요.'}</Dialog.Description>
          </div>
          <Dialog.Close aria-label="AI 쿠폰 추천 닫기" className="-mt-1 -mr-2 grid size-11 shrink-0 cursor-pointer place-items-center rounded-xl text-ink-sub hover:bg-surface-muted focus-visible:outline-2 focus-visible:outline-woori-blue"><X size={24} aria-hidden="true" /></Dialog.Close>
        </div>
        <div key={contentKey} className="min-h-0 flex-1 overflow-y-auto px-3 pt-1 pb-5 sm:px-6">{children}</div>
      </Dialog.Content>
    </Dialog.Portal>
  </Dialog.Root>
}
