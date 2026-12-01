import { Link } from 'react-router-dom'
import { ChevronRight } from 'lucide-react'
import { Skeleton } from '@/components/ui/loading'
import { homeSectionError, homeTimestamp, inventoryTask } from '@/features/home/homeModel'
import { formatCalendarDate } from '@/utils/format'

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

/** AI 제안과 구분한 실제 재고·미입고 발주의 조회 결과. */
export default function HomeBriefing({ query, onInventoryPage, onReceivingPage }) {
  const data = query.isError ? null : query.data
  const inventory = data?.inventory
  const receiving = data?.receiving
  return (
    <section aria-labelledby="home-briefing-title" className="flex min-w-0 flex-col gap-3 rounded-card border border-line bg-white p-4 md:h-full">
      <div className="flex items-center gap-2">
        <h2 id="home-briefing-title" className="text-h2 font-bold text-ink">우리 매장 현황</h2>
        <span className="ml-auto rounded-md bg-woori-tint px-2 py-1 text-caption font-bold text-woori-deep">서버 조회</span>
        <button type="button" disabled={query.isFetching} onClick={() => query.refetch()} className="min-h-11 px-2 text-label font-bold text-woori-deep disabled:opacity-50">새로고침</button>
      </div>
      {query.isError ? <p role="alert" className="text-label text-danger">{query.error.message}</p>
        : query.isPending ? <div role="status" aria-label="매장 현황을 불러오는 중이에요"><Skeleton className="mb-3 h-24 w-full" /><Skeleton className="h-24 w-full" /></div>
          : <>
            <p className="text-caption text-ink-sub">{homeTimestamp(data.fetchedAt)} · 추정 재고와 미입고 발주예요.</p>
            <div className="flex flex-col gap-2">
              <h3 className="text-label font-bold text-ink">재고 확인 대상 {inventory.available ? `${inventory.data.totalElements}개 품목` : '확인 불가'}</h3>
              {!inventory.available ? <p role="alert" className="text-label text-danger">{homeSectionError(inventory, '재고를 확인하지 못했어요.')}</p>
                : <>
                  {!inventory.data.content.length && <p className="rounded-input bg-surface-muted p-4 text-label text-ink-sub">조회된 재고 확인 대상이 없어요.</p>}
                  {inventory.data.content.map((item) => {
                    const task = inventoryTask(item)
                    return <details key={item.itemId} className="rounded-input border border-line px-3 py-2">
                      <summary className="cursor-pointer py-1 text-label font-bold text-ink"><span className={task?.severity === 'urgent' ? 'text-danger' : 'text-amber-800'}>{task?.tag ?? '확인'} · </span>{item.name}</summary>
                      <p className="mt-2 text-caption text-ink-sub">{task?.description}</p>
                      <dl className="my-2 text-caption text-ink-sub">
                        <div className="flex justify-between gap-2"><dt>추정 재고</dt><dd>{quantity(item.estimatedQty, item.unit)}</dd></div>
                        <div className="flex justify-between gap-2"><dt>발주 검토 기준</dt><dd>{quantity(item.reorderPoint, item.unit)}</dd></div>
                        <div className="mt-1"><dt className="inline">기준점 · </dt><dd className="inline">{homeTimestamp(item.baseAt)}</dd></div>
                      </dl>
                      <Link to="/inventory" className="inline-flex min-h-11 items-center text-label font-bold text-woori-deep">재고 화면 보기 <ChevronRight size={16} /></Link>
                    </details>
                  })}
                  <HomePagination label="재고" page={inventory.data} onPage={onInventoryPage} />
                </>}
            </div>
            <div className="flex flex-col gap-2 border-t border-line pt-3">
              <h3 className="text-label font-bold text-ink">미입고 발주 {receiving.available ? `${receiving.data.totalElements}건` : '확인 불가'}</h3>
              <p className="text-caption text-ink-sub">미입고는 실제 도착을 뜻하지 않아요. 도착 후 입고 수량을 확인해 주세요.</p>
              {!receiving.available ? <p role="alert" className="text-label text-danger">{homeSectionError(receiving, '미입고 발주를 확인하지 못했어요.')}</p>
                : <>
                  {!receiving.data.content.length && <p className="rounded-input bg-surface-muted p-4 text-label text-ink-sub">입고가 끝나지 않은 발주가 없어요.</p>}
                  {receiving.data.content.map((order) => <Link key={order.id} to="/orders" className="flex min-h-14 items-center gap-2 rounded-input border border-line px-3 py-2 hover:bg-woori-tint">
                    <span className="min-w-0 flex-1"><span className="block text-label font-bold text-ink">{order.supplierName} · 발주 #{order.id}</span><span className="text-caption text-ink-sub">{ORDER_STATUS[order.status] ?? order.status} · {order.expectedArrival ? `${formatCalendarDate(order.expectedArrival)} 입고 예정` : '입고 예정일 미정'}</span></span><ChevronRight size={16} className="shrink-0 text-woori-deep" />
                  </Link>)}
                  <HomePagination label="미입고 발주" page={receiving.data} onPage={onReceivingPage} />
                </>}
            </div>
          </>}
      <p className="mt-auto border-t border-line pt-3 text-caption text-ink-sub">AI 브리핑·운영 제안은 연결 준비 중이에요.</p>
    </section>
  )
}
