import { useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { ChevronDown, ChevronRight, LoaderCircle, RefreshCw } from 'lucide-react'
import { Skeleton } from '@/components/ui/loading'
import { Sheet } from '@/components/ui/sheet'
import HomeBriefingCard from './HomeBriefingCard'
import { homeTimestamp, homeInventoryPreviewAt, homeSalesPreviewParams } from '@/features/home/homeModel'
import { useHomeInventoryPreview } from '@/features/home/queries'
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

function InventoryCards({ page, pending, error, historical, validDate, date, compact, onPage, onMore }) {
  return <div className="flex flex-col gap-3" aria-label="재고 현황">
    {!validDate ? <p className="text-label text-ink-sub">오늘 또는 이전의 올바른 재고 조회 날짜를 선택해 주세요.</p>
      : pending ? <div role="status" aria-label="재고 현황을 불러오는 중이에요" className="flex flex-col gap-3">{[0, 1, 2].map((key) => <Skeleton key={key} className="h-32 w-full rounded-card" />)}</div>
        : error ? <p role="alert" className="text-label text-danger">{error}</p>
          : page && <>
            {!page.content.length && <p className="rounded-card border border-line py-8 text-center text-label text-ink-sub">{historical ? '현재 사용 중인 품목이 없어요.' : '조회된 재고 확인 대상이 없어요.'}</p>}
            <ul aria-label={historical ? '과거 추정 재고' : '지금 확인할 재고'} className="flex flex-col gap-3">
              {(compact ? page.content.slice(0, 3) : page.content).map((item) => <li key={`${date}:${item.itemId}`}><HomeBriefingCard item={item} historical={historical} /></li>)}
            </ul>
            {compact ? (page.totalElements > 3 || page.number > 0) && <button type="button" onClick={onMore} className="inline-flex min-h-11 items-center justify-end text-caption font-bold text-woori-deep">재고 전체 보기 · {page.totalElements}개 품목 <ChevronRight size={16} /></button>
              : <HomePagination label="재고" page={page} onPage={onPage} />}
          </>}
  </div>
}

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

/** 기존 카드 배치를 유지한다. 과거 조회는 재고 수량만, 미입고 발주는 현재 기준이다. */
export default function HomeBriefing({ query, onInventoryPage, onReceivingPage }) {
  const today = todayDateKey()
  const [date, setDate] = useState(today)
  const [previewPage, setPreviewPage] = useState(0)
  const [refreshFeedback, setRefreshFeedback] = useState('')
  const [panel, setPanel] = useState(null)
  const requestSequence = useRef(0)
  const historical = date !== today
  const validDate = Boolean(homeSalesPreviewParams(date, today))
  const at = homeInventoryPreviewAt(date, today)
  const preview = useHomeInventoryPreview(date, today, previewPage)
  const data = query.isError ? null : query.data
  const inventory = historical ? preview.isError ? null : preview.data : data?.inventory.available ? data.inventory.data : null
  const inventoryPending = historical ? validDate && preview.isPending : query.isPending
  const inventoryError = historical ? preview.error?.message : query.error?.message ?? data?.inventory.error?.message
  const receiving = data?.receiving.available ? data.receiving.data : null
  const receivingError = query.error?.message ?? data?.receiving.error?.message
  const refreshing = query.isFetching || (historical && preview.isFetching)
  const failed = query.isError || (historical && preview.isError)
  const countLabel = historical ? inventory ? `조회 ${inventory.totalElements}품목` : '재고 확인 중'
    : inventory && receiving ? `할 일 ${inventory.totalElements + receiving.totalElements}건` : query.isPending ? '확인 중' : '일부 미확보'
  const changeDate = (next) => {
    requestSequence.current += 1
    setDate(next)
    setPreviewPage(0)
    onInventoryPage(0)
    setRefreshFeedback('')
  }
  const closePanel = (open) => {
    if (open) return
    setPanel(null)
    setPreviewPage(0)
    onInventoryPage(0)
    onReceivingPage(0)
  }
  const refresh = async () => {
    if (refreshing) return
    const sequence = ++requestSequence.current
    setRefreshFeedback('')
    const [current, past] = await Promise.all([query.refetch(), historical && at ? preview.refetch() : null])
    if (sequence !== requestSequence.current) return
    const error = current.error ?? past?.error
    const inventoryOk = historical ? past?.isSuccess : current.data?.inventory.available
    setRefreshFeedback(error ? `새로고침하지 못했어요. ${error.message}`
      : inventoryOk && current.data?.receiving.available ? '새로고침 완료 · 매장 현황을 불러왔어요.' : '새로고침 완료 · 일부 현황은 확인하지 못했어요.')
  }
  const refreshNotice = refreshing ? <p role="status" className="flex items-center gap-2 rounded-input bg-woori-tint p-3 text-caption font-medium text-woori-deep"><LoaderCircle size={17} aria-hidden="true" className="shrink-0 animate-spin" />매장 현황을 새로고침하고 있어요.</p>
    : refreshFeedback && <p role={failed ? 'alert' : 'status'} className={`rounded-input p-3 text-caption ${failed ? 'bg-danger-bg text-danger' : 'bg-woori-tint text-woori-deep'}`}>{refreshFeedback}</p>
  const inventoryProps = { page: inventory, pending: inventoryPending, error: inventoryError, historical, validDate, date, onPage: historical ? setPreviewPage : onInventoryPage }

  return <section aria-labelledby="home-briefing-title" aria-busy={refreshing} className="flex min-w-0 flex-col gap-4 rounded-card border border-line bg-white p-4 md:h-full">
    <div className="flex items-start gap-2">
      <div className="flex min-w-0 flex-1 flex-wrap items-center gap-2">
        <h2 id="home-briefing-title" className="text-h2 font-bold text-ink">우리 매장 현황</h2>
        <span title="AI 브리핑 연결 준비 중" className="rounded-md bg-woori-tint px-2 py-1 text-[12px] font-bold text-woori-deep">AI 준비 중</span>
        <span className="num rounded-md bg-woori-tint px-2 py-1 text-[13px] leading-none font-bold text-woori-deep">{countLabel}</span>
      </div>
      <button type="button" onClick={() => setPanel('all')} className="-mt-1 -mr-2 ml-auto inline-flex min-h-11 shrink-0 items-center px-2 text-label font-bold text-woori-deep">전체 보기 ›</button>
    </div>
    <div className="flex flex-wrap items-start gap-x-3 gap-y-1">
      <button type="button" disabled={refreshing} onClick={refresh} className="inline-flex min-h-11 items-center gap-1 text-caption font-bold text-woori-deep disabled:opacity-50"><RefreshCw size={14} aria-hidden="true" className={refreshing ? 'animate-spin' : ''} />{refreshing ? '새로고침 중' : '새로고침'}</button>
      <details className="group min-w-0 flex-1 text-caption text-ink-sub">
        <summary className="flex min-h-11 cursor-pointer list-none items-center justify-end gap-1">조회 날짜 (임시 확인)<ChevronDown size={14} aria-hidden="true" className="group-open:rotate-180" /></summary>
        <div className="flex flex-wrap items-center gap-2 rounded-input bg-surface-muted p-3">
          <label htmlFor="home-inventory-date" className="text-caption font-medium">재고 조회 날짜</label>
          <input id="home-inventory-date" type="date" value={date} max={today} onChange={(event) => changeDate(event.target.value)} className="h-11 min-w-0 max-w-full rounded-input border border-line bg-white px-2 text-label text-ink" />
          <button type="button" onClick={() => changeDate('2026-11-23')} className="min-h-11 rounded-lg px-2 font-bold text-woori-deep">11/23 확인</button>
          <button type="button" onClick={() => changeDate(today)} disabled={!historical} className="min-h-11 rounded-lg px-2 font-bold text-woori-deep disabled:opacity-40">현재로</button>
          <p>과거 날짜는 재고 수량만 확인해요. 미입고 발주는 항상 현재 상태로 표시해요.</p>
        </div>
      </details>
    </div>
    {refreshNotice}
    {historical && validDate && <div role="status" className="text-caption text-ink-sub"><p className="font-bold text-woori-deep">{formatCalendarDate(date)} 추정 재고 · 임시 확인 중</p><p>현재 사용 중인 품목을 선택 날짜의 마지막 시각까지 기록으로 계산해요. 과거 부족 판정·발주 기준은 표시하지 않으며, 당시 실측 수량과 다를 수 있어요.</p></div>}
    <InventoryCards {...inventoryProps} compact onMore={() => setPanel('all')} />
    <ul aria-label="추가로 확인할 일" className="flex flex-col divide-y divide-line rounded-card border border-line bg-white px-4">
      <li><button type="button" onClick={() => setPanel('receiving')} disabled={!receiving} className="flex min-h-14 w-full items-center gap-2 text-left text-label disabled:opacity-60"><span className="min-w-0 flex-1 font-medium text-ink">미입고 발주 확인</span><span className="num shrink-0 font-bold text-woori-deep">{receiving ? `${receiving.totalElements}건` : query.isPending ? '확인 중' : '확인 불가'}</span><ChevronRight size={16} aria-hidden="true" className="shrink-0 text-woori-deep" /></button>{receivingError && <p role="alert" className="pb-3 text-caption text-danger">{receivingError}</p>}</li>
      <li><div aria-disabled="true" className="flex min-h-14 items-center gap-2 text-label"><span className="min-w-0 flex-1 font-medium text-ink">프로모션 승인</span><span className="shrink-0 text-caption text-ink-sub">연결 준비 중</span></div></li>
    </ul>
    <p className="mt-auto text-[11px] text-ink-sub">재고 기록 기준 · 미입고 발주는 현재 기준이에요. AI 브리핑·운영 제안은 연결 준비 중이에요.</p>
    <Sheet open={panel !== null} onOpenChange={closePanel} title={panel === 'receiving' ? '미입고 발주 확인' : '우리 매장 현황 전체 보기'} description={historical ? `재고는 ${date} 추정 수량, 미입고 발주는 현재 상태예요.` : '재고 기록과 현재 미입고 발주를 확인해요. 실제 도착 여부는 입고 시 확인해 주세요.'} footer={<button type="button" disabled={refreshing} onClick={refresh} className="inline-flex min-h-12 items-center justify-center gap-2 rounded-input border border-woori-deep text-label font-bold text-woori-deep disabled:opacity-50"><RefreshCw size={16} aria-hidden="true" className={refreshing ? 'animate-spin' : ''} />{refreshing ? '새로고침 중' : '새로고침'}</button>}>
      <div className="flex flex-col gap-4 pb-4">
        {refreshNotice}
        {panel === 'all' && <InventoryCards {...inventoryProps} />}
        <ReceivingList page={receiving} pending={query.isPending} error={receivingError} fetchedAt={data?.fetchedAt} onPage={onReceivingPage} />
      </div>
    </Sheet>
  </section>
}
