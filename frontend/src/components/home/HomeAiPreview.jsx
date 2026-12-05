import { useRef, useState } from 'react'
import { Dialog } from 'radix-ui'
import { Sparkles, X } from 'lucide-react'
import HomeAiAnalysis, { HomeTaskRow } from './HomeAiAnalysis'
import { canRequestAnalysis, homeAnalysisView, homePreviewTasks } from '@/features/home/homeAnalysisModel'

/** 저장된 할 일·제안은 한 줄씩 먼저 표시하고 근거는 상세에서 확인한다. */
export default function HomeAiPreview({ analysis, suggestionTypes, suggestions, suggestionsPending, suggestionsError, onRetrySuggestions }) {
  const [open, setOpen] = useState(false)
  const triggerRef = useRef(null)
  const view = homeAnalysisView(analysis)
  const tasks = homePreviewTasks(view.result, suggestions)
  const showAnalysis = () => {
    setOpen(true)
    if (canRequestAnalysis(view)) analysis.request(view.refresh)
  }

  return <>
    {tasks.length > 0 && <ul aria-label="먼저 처리할 일" className="flex min-w-0 flex-col gap-2">{tasks.map((task, index) => <li key={index} className="min-w-0"><HomeTaskRow task={task} compact /></li>)}</ul>}
    {view.stale && tasks.length > 0 && <p role="status" className="text-caption text-warning">이전 분석 결과입니다.</p>}
    {view.kind === 'error' && <p role="alert" className="text-caption text-danger">{view.message}<button type="button" onClick={analysis.retry} className="ml-2 min-h-11 font-bold underline">다시 조회</button></p>}
    {suggestionsError && <p role="alert" className="text-caption text-danger">{suggestionsError}<button type="button" onClick={onRetrySuggestions} className="ml-2 min-h-11 font-bold underline">제안 다시 조회</button></p>}
    {!tasks.length && (view.busy || view.kind === 'loading' || suggestionsPending) && <p role="status" className="text-label text-ink-sub">운영 제안을 준비하고 있습니다.</p>}
    {!view.busy && view.failure && <p role="alert" className="text-caption text-danger">{view.failure}</p>}
    {!view.busy && view.lost && <p role="alert" className="text-caption text-danger">{view.lost}<button type="button" onClick={analysis.recheck} className="ml-2 min-h-11 font-bold underline">다시 확인</button></p>}
    {!tasks.length && !view.busy && !view.failure && !view.lost && view.kind !== 'loading' && view.kind !== 'error' && !suggestionsPending && !suggestionsError && <p className="text-label text-ink-sub">아직 등록된 운영 제안이 없습니다.</p>}
    <div className="flex items-center justify-end rounded-input bg-woori-tint p-2">
      <button ref={triggerRef} type="button" onClick={showAnalysis} disabled={view.kind === 'loading'} aria-haspopup="dialog" className="assistant-action inline-flex min-h-9 shrink-0 items-center justify-center gap-1.5 rounded-xl bg-white px-3 py-2 text-[11px] font-bold text-woori-deep shadow-sm transition-shadow hover:shadow-md focus-visible:outline-2 focus-visible:outline-woori-blue disabled:opacity-50 sm:text-[12px]"><Sparkles size={15} aria-hidden="true" />AI 운영 분석</button>
    </div>
    <Dialog.Root open={open} onOpenChange={setOpen}>
      <Dialog.Portal>
        <Dialog.Overlay className="animate-fade-in fixed inset-0 z-[60] bg-black/45" />
        <Dialog.Content onCloseAutoFocus={(event) => { event.preventDefault(); triggerRef.current?.focus() }} className="animate-sheet-in fixed inset-x-2 bottom-0 z-[60] flex max-h-[94dvh] flex-col rounded-t-[28px] bg-white pb-[env(safe-area-inset-bottom)] shadow-xl outline-none lg:animate-toast-top lg:inset-x-auto lg:top-1/2 lg:bottom-auto lg:left-1/2 lg:max-h-[92dvh] lg:w-[min(760px,calc(100vw-48px))] lg:-translate-x-1/2 lg:-translate-y-1/2 lg:rounded-[28px]">
          <span aria-hidden="true" className="mx-auto mt-2 h-1.5 w-12 shrink-0 rounded-full bg-[#d9dce2]" />
          <div className="flex shrink-0 items-start gap-2 px-4 pt-4 pb-3 sm:px-6 sm:pt-5">
            <div className="min-w-0 flex-1">
              <Dialog.Title className="flex items-center gap-2 text-[21px] font-bold text-ink sm:text-2xl"><Sparkles size={25} aria-hidden="true" className="shrink-0 text-woori-blue" />AI 운영 분석</Dialog.Title>
              <Dialog.Description className="mt-2 text-[12px] leading-relaxed text-ink-sub sm:text-label">매출·재고·발주와 운영 제안을 함께 살펴봐요.</Dialog.Description>
            </div>
            <Dialog.Close aria-label="AI 운영 분석 닫기" className="-mt-1 -mr-2 grid size-11 shrink-0 cursor-pointer place-items-center rounded-xl text-ink-sub hover:bg-surface-muted focus-visible:outline-2 focus-visible:outline-woori-blue"><X size={24} aria-hidden="true" /></Dialog.Close>
          </div>
          <div className="min-h-0 flex-1 overflow-y-auto px-3 pb-5 sm:px-6">
            <HomeAiAnalysis analysis={analysis} embedded suggestionTypes={suggestionTypes} />
          </div>
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  </>
}
