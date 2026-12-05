import { Link } from 'react-router-dom'
import { Wallet } from 'lucide-react'
import { Skeleton } from '@/components/ui/loading'
import { homeComparisonLabel, homeSectionError } from '@/features/home/homeModel'
import { formatSalesRate, formatSalesWon, salesChangeDirection } from '@/features/sales/salesModel'

export default function HomeSalesCard({ home }) {
  const data = home.isError ? null : home.data
  const sales = data?.sales.available ? data.sales.data : null
  const error = home.isError ? home.error.message : data && !data.sales.available ? homeSectionError(data.sales, '매출을 확인하지 못했어요.') : null
  const change = sales?.comparison?.salesAmount
  const direction = salesChangeDirection(change)

  return (
    <section
      aria-labelledby="home-sales-title"
      className="flex min-w-0 flex-col gap-3 md:col-start-2 md:row-start-1"
      style={{
        '--color-woori-deep': '#2B65A7',
        '--color-woori-tint': '#EFF5FA',
        '--color-surface-muted': '#EFF5FA',
        '--color-ink': '#191F2B',
      }}
    >
      <div className="flex items-center gap-2">
        <h2 id="home-sales-title" className="text-h2 font-bold text-ink">오늘 매출</h2>
      </div>
      <div className="flex min-w-0 flex-col gap-3 rounded-card border border-line/60 bg-surface-muted p-4 sm:p-5">
        <div className="flex items-center justify-between gap-2">
          <p className="flex items-center gap-2 text-label font-bold text-woori-deep"><Wallet size={18} aria-hidden="true" />총 매출</p>
          <Link to="/sales" className="inline-flex min-h-11 shrink-0 items-center text-label font-bold text-woori-deep">더보기 ›</Link>
        </div>
        {home.isPending ? <div role="status" aria-label="매출을 불러오는 중이에요"><Skeleton className="h-10 w-3/5" /></div>
          : error ? <p role="alert" className="text-label text-danger">{error}</p>
            : sales && <>
              <p className="num break-words text-[32px] leading-tight font-bold text-ink sm:text-[36px]">{formatSalesWon(sales.totals.salesAmount)}</p>
              <div className="flex flex-wrap items-center gap-2">
                <span className={`num inline-flex items-center rounded-chip px-2.5 py-1 text-caption font-bold ${direction > 0 ? 'bg-danger-bg text-danger' : direction < 0 ? 'bg-woori-tint text-woori-deep' : 'bg-white/70 text-ink-sub'}`}>{direction > 0 ? '▲ ' : direction < 0 ? '▼ ' : ''}{formatSalesRate(change)}</span>
              </div>
              <p className="text-[11px] leading-relaxed text-ink-sub">{homeComparisonLabel(sales)}</p>
              {sales.totals.salesAmount == null && <p className="text-caption text-ink-sub">오늘 매출 자료를 아직 받지 못했어요. 0원이라는 뜻은 아니에요.</p>}
            </>}
      </div>
    </section>
  )
}
