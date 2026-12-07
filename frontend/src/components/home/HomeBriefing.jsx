import { useState } from 'react'
import { Link } from 'react-router-dom'
import { ChevronRight } from 'lucide-react'
import { Skeleton } from '@/components/ui/loading'
import { Sheet } from '@/components/ui/sheet'
import HomeAiPreview from './HomeAiPreview'
import { homeShortageSummary } from '@/features/home/homeAnalysisModel'
import { useHomeShortages, useHomeSuggestionGroups } from '@/features/home/queries'
import { useFinanceFundsPlan } from '@/features/finance/queries'
import { FUNDS_INPUT } from '@/features/finance/fundsPlanModel'
import { homeTimestamp } from '@/features/home/homeModel'
import { formatCalendarDate, todayDateKey } from '@/utils/format'

export function HomePagination({ label, page, onPage }) {
  if (!page || (page.totalPages <= 1 && page.number === 0)) return null
  return <nav aria-label={`${label} 페이지`} className="flex items-center justify-end gap-2 text-caption text-ink-sub">
    <button type="button" disabled={page.number === 0} onClick={() => onPage(Math.max(0, page.number - 1))} className="min-h-11 rounded-lg px-2 hover:bg-surface-muted disabled:opacity-40">이전</button>
    <span>{page.number >= page.totalPages ? '목록이 변경됐어요.' : `${page.number + 1} / ${page.totalPages}`}</span>
    <button type="button" disabled={page.last} onClick={() => onPage(page.number + 1)} className="min-h-11 rounded-lg px-2 hover:bg-surface-muted disabled:opacity-40">다음</button>
  </nav>
}

const ORDER_STATUS = { REQUESTED: '요청됨', ACCEPTED: '접수됨', SHIPPING: '배송 중', PARTIALLY_RECEIVED: '일부 입고' }

function ReceivingList({ page, pending, error, fetchedAt, onPage }) {
  return <div className="flex flex-col gap-2" aria-label="현재 미입고 발주">
    <h3 className="text-label font-bold text-ink">미입고 발주 · 현재 기준 {page ? `${page.totalElements}건` : '확인 불가'}</h3>
    <p className="text-caption text-ink-sub">미입고는 실제 도착을 뜻하지 않아요. 도착 후 입고 수량을 확인해 주세요.</p>
    {fetchedAt && <p className="text-caption text-ink-sub">현재 현황 조회 · {homeTimestamp(fetchedAt)}</p>}
    {pending ? <div role="status" aria-label="미입고 발주를 불러오는 중이에요"><Skeleton className="h-20 w-full" /></div>
      : error ? <p role="alert" className="text-label text-danger">{error}</p>
        : page && <>
          {!page.content.length && <p className="rounded-input bg-surface-muted p-4 text-label text-ink-sub">입고가 끝나지 않은 발주가 없어요.</p>}
          {page.content.map((order) => <Link key={order.id} to="/orders" className="flex min-h-14 items-center gap-2 rounded-input border border-line px-3 py-2 hover:bg-woori-tint"><span className="min-w-0 flex-1"><span className="block text-label font-bold text-ink">{order.supplierName} · 발주 #{order.id}</span><span className="text-caption text-ink-sub">{ORDER_STATUS[order.status] ?? order.status} · {order.expectedArrival ? `${formatCalendarDate(order.expectedArrival)} 입고 예정` : '입고 예정일 미정'}</span></span><ChevronRight size={16} className="shrink-0 text-woori-deep" /></Link>)}
          <HomePagination label="미입고 발주" page={page} onPage={onPage} />
        </>}
  </div>
}

/** 고정된 네 유형의 제안과 별도의 실제 재고·입고 확인을 표시한다. */
export default function HomeBriefing({ query, onReceivingPage }) {
  const [receivingOpen, setReceivingOpen] = useState(false)
  const shortages = useHomeShortages()
  const suggestionQueries = useHomeSuggestionGroups()
  const finance = useFinanceFundsPlan(FUNDS_INPUT, todayDateKey())
  const shortageText = homeShortageSummary(shortages.isError ? null : shortages.data)
  const data = query.isError ? null : query.data
  const receiving = data?.receiving.available ? data.receiving.data : null
  const receivingError = query.error?.message ?? data?.receiving.error?.message
  const closePanel = (open) => {
    setReceivingOpen(open)
    if (!open) onReceivingPage(0)
  }

  return <>
    <section aria-labelledby="home-briefing-title" aria-busy={Object.values(suggestionQueries).some((item) => item.isFetching) || finance.isFetching} className="flex min-w-0 flex-col gap-3 rounded-card border border-line bg-white p-5">
      <h2 id="home-briefing-title" className="text-h2 font-bold text-ink">AI 운영 제안</h2>
      <HomeAiPreview queries={suggestionQueries} finance={finance} />
    </section>
    {(shortageText || shortages.isError || receiving?.totalElements > 0 || receivingError) && <section aria-label="재고·입고 확인" className="mt-3 flex min-w-0 flex-col gap-3 rounded-card border border-line bg-white p-5">
      {shortageText && <Link to="/inventory?status=SHORTAGE" title={shortageText} className="flex min-h-11 min-w-0 items-center gap-2 rounded-input bg-warning-bg px-3 py-2 text-caption font-bold text-ink focus-visible:outline-2 focus-visible:outline-woori-blue">
        <span className="min-w-0 flex-1 truncate">{shortageText}</span><ChevronRight size={16} aria-hidden="true" className="shrink-0 text-woori-deep" />
      </Link>}
      {shortages.isError && <p role="alert" className="text-caption text-danger">{shortages.error.message}<button type="button" onClick={() => shortages.refetch()} className="ml-2 min-h-11 font-bold underline">재고 다시 조회</button></p>}
      {receiving?.totalElements > 0 && <button type="button" onClick={() => setReceivingOpen(true)} className="flex min-h-11 items-center justify-between gap-2 text-caption font-medium text-woori-deep">미입고 발주 {receiving.totalElements}건<ChevronRight size={16} aria-hidden="true" /></button>}
      {receivingError && <p role="alert" className="text-caption text-danger">{receivingError}</p>}
    </section>}
    <Sheet open={receivingOpen} onOpenChange={closePanel} title="미입고 발주">
      <div className="flex flex-col gap-4 pb-4">
        <ReceivingList page={receiving} pending={query.isPending} error={receivingError} fetchedAt={data?.fetchedAt} onPage={onReceivingPage} />
      </div>
    </Sheet>
  </>
}
