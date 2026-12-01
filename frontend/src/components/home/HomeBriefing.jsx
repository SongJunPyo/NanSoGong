import { useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { ChevronRight, LoaderCircle, RefreshCw } from 'lucide-react'
import { Skeleton } from '@/components/ui/loading'
import { homeTimestamp, inventoryTask, homeInventoryPreviewAt, homeSalesPreviewParams } from '@/features/home/homeModel'
import { useHomeInventoryPreview } from '@/features/home/queries'
import { formatCalendarDate, todayDateKey } from '@/utils/format'

export function HomePagination({ label, page, onPage }) {
  if (!page || (page.totalPages <= 1 && page.number === 0)) return null
  return (
    <nav aria-label={`${label} 페이지`} className="flex items-center justify-end gap-2 text-caption text-ink-sub">
      <button type="button" disabled={page.number === 0} onClick={() => onPage(Math.max(0, page.number - 1))} className="min-h-11 rounded-lg px-2 hover:bg-surface-muted disabled:opacity-40">이전</button>
      <span>{page.number >= page.totalPages ? '목록이 변경됐어요.' : `${page.number + 1} / ${page.totalPages}`}</span>
      <button type="button" disabled={page.last} onClick={() => onPage(page.number + 1)} className="min-h-11 rounded-lg px-2 hover:bg-surface-muted disabled:opacity-40">다음</button>
    </nav>
  )
}

const quantity = (value, unit) => value == null ? '확인 불가' : `${Number(value)}${({ G: 'g', ML: 'ml', EA: '개' })[unit] ?? unit}`
const ORDER_STATUS = { REQUESTED: '요청됨', ACCEPTED: '접수됨', SHIPPING: '배송 중', PARTIALLY_RECEIVED: '일부 입고' }

/** 과거 날짜는 재고 수량만 조회한다. 미입고 발주는 현재 기준임을 함께 표시한다. */
export default function HomeBriefing({ query, onInventoryPage, onReceivingPage }) {
  const today = todayDateKey()
  const [date, setDate] = useState(today)
  const [previewPage, setPreviewPage] = useState(0)
  const [refreshFeedback, setRefreshFeedback] = useState('')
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
  const changeDate = (next) => {
    requestSequence.current += 1
    setDate(next)
    setPreviewPage(0)
    onInventoryPage(0)
    setRefreshFeedback('')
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
  return (
    <section aria-labelledby="home-briefing-title" aria-busy={refreshing} className="flex min-w-0 flex-col gap-3 rounded-card border border-line bg-white p-4 md:h-full">
      <div className="flex flex-wrap items-center gap-2">
        <h2 id="home-briefing-title" className="text-h2 font-bold text-ink">우리 매장 현황</h2>
        <span className="ml-auto rounded-md bg-woori-tint px-2 py-1 text-caption font-bold text-woori-deep">서버 조회</span>
        <button type="button" disabled={refreshing} onClick={refresh} className="inline-flex min-h-11 items-center gap-1 px-2 text-label font-bold text-woori-deep disabled:opacity-50"><RefreshCw size={15} aria-hidden="true" className={refreshing ? 'animate-spin' : ''} />{refreshing ? '새로고침 중' : '새로고침'}</button>
      </div>
      <div className="flex flex-wrap items-center gap-2">
        <label htmlFor="home-inventory-date" className="text-caption font-medium text-ink-sub">재고 조회 날짜 (임시 확인)</label>
        <input id="home-inventory-date" type="date" value={date} max={today} onChange={(event) => changeDate(event.target.value)} className="h-11 min-w-0 max-w-full rounded-input border border-line bg-white px-2 text-label text-ink" />
        <button type="button" onClick={() => changeDate('2026-11-23')} className="min-h-11 rounded-lg px-2 text-caption font-bold text-woori-deep hover:bg-woori-tint">11/23 확인</button>
        <button type="button" onClick={() => changeDate(today)} disabled={!historical} className="min-h-11 rounded-lg px-2 text-caption font-bold text-woori-deep hover:bg-woori-tint disabled:opacity-40">현재로</button>
      </div>
      <p className="text-caption text-ink-sub">과거 날짜는 재고 수량만 확인해요. 미입고 발주는 항상 현재 상태로 표시해요.</p>
      {refreshing && <p role="status" className="flex items-center gap-2 rounded-input bg-woori-tint p-3 text-caption font-medium text-woori-deep"><LoaderCircle size={17} aria-hidden="true" className="shrink-0 animate-spin" />매장 현황을 새로고침하고 있어요.</p>}
      {!refreshing && refreshFeedback && <p role={failed ? 'alert' : 'status'} className={`rounded-input p-3 text-caption ${failed ? 'bg-danger-bg text-danger' : 'bg-woori-tint text-woori-deep'}`}>{refreshFeedback}</p>}
      <div className="flex flex-col gap-2" aria-label="재고 현황">
        <h3 className="text-label font-bold text-ink">{historical && validDate ? `${formatCalendarDate(date)} 추정 재고` : '재고 확인 대상'} {inventory ? `${inventory.totalElements}개 품목` : inventoryPending ? '확인 중' : '확인 불가'}</h3>
        {historical && validDate && <p className="text-caption text-ink-sub">현재 사용 중인 품목을 {date}의 마지막 시각까지 기록으로 계산해요. 과거 부족 판정·발주 기준은 표시하지 않으며, 당시 실측 수량과 다를 수 있어요.</p>}
        {!validDate ? <p className="text-label text-ink-sub">오늘 또는 이전의 올바른 재고 조회 날짜를 선택해 주세요.</p>
          : inventoryPending ? <div role="status" aria-label="재고 현황을 불러오는 중이에요"><Skeleton className="h-24 w-full" /></div>
            : inventoryError ? <p role="alert" className="text-label text-danger">{inventoryError}</p>
              : inventory && <>
                {!inventory.content.length && <p className="rounded-input bg-surface-muted p-4 text-label text-ink-sub">{historical ? '현재 사용 중인 품목이 없어요.' : '조회된 재고 확인 대상이 없어요.'}</p>}
                {inventory.content.map((item) => {
                  const task = historical ? null : inventoryTask(item)
                  const tag = historical ? item.initialized ? '과거 추정' : '기준점 없음' : task?.tag ?? '확인'
                  return <details key={`${date}:${item.itemId}`} className="rounded-input border border-line px-3 py-2">
                    <summary className="cursor-pointer py-1 text-label font-bold text-ink"><span className={historical ? 'text-woori-deep' : task?.severity === 'urgent' ? 'text-danger' : 'text-amber-800'}>{tag} · </span>{item.name}</summary>
                    <p className="mt-2 text-caption text-ink-sub">{historical ? item.initialized ? '선택한 날짜까지의 초기 재고·실사·변동 기록으로 계산한 추정 수량이에요.' : '선택한 날짜 이전의 기준점이 없어 수량을 계산할 수 없어요. 0이라는 뜻은 아니에요.' : task?.description}</p>
                    <dl className="my-2 text-caption text-ink-sub">
                      <div className="flex justify-between gap-2"><dt>추정 재고</dt><dd>{quantity(item.estimatedQty, item.unit)}</dd></div>
                      {!historical && <div className="flex justify-between gap-2"><dt>발주 검토 기준</dt><dd>{quantity(item.reorderPoint, item.unit)}</dd></div>}
                      <div className="mt-1"><dt className="inline">기준점 · </dt><dd className="inline">{homeTimestamp(item.baseAt)}</dd></div>
                      {historical && <div className="mt-1"><dt className="inline">기록 조회 기준 · </dt><dd className="inline">{homeTimestamp(item.asOf)}</dd></div>}
                    </dl>
                    <Link to="/inventory" className="inline-flex min-h-11 items-center text-label font-bold text-woori-deep">재고 화면 보기 <ChevronRight size={16} /></Link>
                  </details>
                })}
                <HomePagination label="재고" page={inventory} onPage={historical ? setPreviewPage : onInventoryPage} />
              </>}
      </div>
      <div className="flex flex-col gap-2 border-t border-line pt-3" aria-label="현재 미입고 발주">
        <h3 className="text-label font-bold text-ink">미입고 발주 · 현재 기준 {receiving ? `${receiving.totalElements}건` : '확인 불가'}</h3>
        <p className="text-caption text-ink-sub">미입고는 실제 도착을 뜻하지 않아요. 도착 후 입고 수량을 확인해 주세요.</p>
        {data && <p className="text-caption text-ink-sub">현재 현황 조회 · {homeTimestamp(data.fetchedAt)}</p>}
        {query.isPending ? <div role="status" aria-label="미입고 발주를 불러오는 중이에요"><Skeleton className="h-20 w-full" /></div>
          : receivingError ? <p role="alert" className="text-label text-danger">{receivingError}</p>
            : receiving && <>
              {!receiving.content.length && <p className="rounded-input bg-surface-muted p-4 text-label text-ink-sub">입고가 끝나지 않은 발주가 없어요.</p>}
              {receiving.content.map((order) => <Link key={order.id} to="/orders" className="flex min-h-14 items-center gap-2 rounded-input border border-line px-3 py-2 hover:bg-woori-tint">
                <span className="min-w-0 flex-1"><span className="block text-label font-bold text-ink">{order.supplierName} · 발주 #{order.id}</span><span className="text-caption text-ink-sub">{ORDER_STATUS[order.status] ?? order.status} · {order.expectedArrival ? `${formatCalendarDate(order.expectedArrival)} 입고 예정` : '입고 예정일 미정'}</span></span><ChevronRight size={16} className="shrink-0 text-woori-deep" />
              </Link>)}
              <HomePagination label="미입고 발주" page={receiving} onPage={onReceivingPage} />
            </>}
      </div>
      <p className="mt-auto border-t border-line pt-3 text-caption text-ink-sub">AI 브리핑·운영 제안은 연결 준비 중이에요.</p>
    </section>
  )
}
