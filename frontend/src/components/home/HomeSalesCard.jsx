import { Link } from 'react-router-dom'
import { ChevronRight } from 'lucide-react'
import { Skeleton } from '@/components/ui/loading'
import { homeComparisonLabel, homeOpenState, homeSectionError } from '@/features/home/homeModel'
import { useHomeStore } from '@/features/home/queries'
import { formatSalesRate, formatSalesWon, salesChangeDirection } from '@/features/sales/salesModel'

export default function HomeSalesCard({ home }) {
  const store = useHomeStore()
  const openState = homeOpenState(store.isError ? null : store.data)
  const data = home.isError ? null : home.data
  const sales = data?.sales.available ? data.sales.data : null
  const error = home.isError ? home.error.message : data && !data.sales.available ? homeSectionError(data.sales, '매출을 확인하지 못했어요.') : null
  const change = sales?.comparison?.salesAmount
  const direction = salesChangeDirection(change)
  const missingSales = sales?.totals.salesAmount == null
  const emptyMessage = openState.label === '영업 전'
    ? '현재 영업 전입니다.'
    : missingSales ? '오늘 매출 자료를 아직 받지 못했습니다.' : '오늘 발생한 매출이 없습니다.'

  return (
    <section
      aria-labelledby="home-sales-title"
      className="flex min-w-0 flex-col gap-3 md:col-start-2 md:row-start-1"
    >
      <div className="flex min-w-0 flex-col gap-3 rounded-card bg-surface-muted p-5 sm:p-5">
        <div className="flex items-center justify-between gap-2">
          <h2 id="home-sales-title" className="text-h2 font-bold text-ink">총 매출</h2>
          <Link to="/sales" className="-mr-2 inline-flex min-h-11 shrink-0 items-center gap-1 px-2 text-caption font-bold text-woori-deep">자세히<ChevronRight size={16} aria-hidden="true" /></Link>
        </div>
        {home.isPending ? <div role="status" aria-label="매출을 불러오는 중이에요"><Skeleton className="h-10 w-3/5" /></div>
          : error ? <p role="alert" className="text-label text-danger">{error}</p>
            : sales && <>
              <p className="num break-words text-[32px] leading-tight font-bold text-ink sm:text-[36px]">{formatSalesWon(sales.totals.salesAmount)}</p>
              {!missingSales && <div className="flex flex-wrap items-center gap-2">
                <span className={`num inline-flex items-center rounded-chip px-2.5 py-1 text-caption font-bold ${direction > 0 ? 'bg-danger-bg text-danger' : direction < 0 ? 'bg-woori-tint text-woori-deep' : 'bg-white/70 text-ink-sub'}`}>{direction > 0 ? '▲ ' : direction < 0 ? '▼ ' : ''}{formatSalesRate(change)}</span>
              </div>}
              {!missingSales && <p className="text-[11px] leading-relaxed text-ink-sub">{homeComparisonLabel(sales)} · 오늘은 진행 중입니다.</p>}
              {(missingSales || Number(sales.totals.salesAmount) === 0) && <p role="status" className="text-label text-ink-sub">{emptyMessage}</p>}
            </>}
      </div>
    </section>
  )
}
