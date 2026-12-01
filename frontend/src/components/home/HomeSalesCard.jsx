import { Link } from 'react-router-dom'
import { RefreshCw } from 'lucide-react'
import { Skeleton } from '@/components/ui/loading'
import { homeComparisonLabel, homeSectionError, homeTimestamp } from '@/features/home/homeModel'
import { formatSalesCount, formatSalesRate, formatSalesWon, salesConnectionNotice, salesReceivedLabel } from '@/features/sales/salesModel'
import { weatherNow } from '@/features/weather/weatherView'

export default function HomeSalesCard({ home }) {
  const data = home.isError ? null : home.data
  const sales = data?.sales.available ? data.sales.data : null
  const error = home.isError ? home.error.message : data && !data.sales.available ? homeSectionError(data.sales, '매출을 확인하지 못했어요.') : null
  const weather = data?.weather.available ? data.weather.data : null
  const w = weatherNow(weather)
  const connectionNotice = sales ? salesConnectionNotice(sales.connections) : ''

  return (
    <section aria-labelledby="home-sales-title" className="flex min-w-0 flex-col gap-2 rounded-card bg-woori-tint p-4 md:col-start-2 md:row-start-1">
      <div className="flex items-center gap-2">
        <h2 id="home-sales-title" className="text-h2 font-bold text-ink">오늘 매출</h2>
        <button type="button" onClick={() => home.refetch()} disabled={home.isFetching} aria-label="오늘 매출 새로고침" className="flex size-11 shrink-0 items-center justify-center rounded-lg text-ink-sub hover:bg-white/70 disabled:opacity-50"><RefreshCw size={18} className={home.isFetching ? 'animate-spin' : ''} /></button>
        <Link to="/sales" className="ml-auto inline-flex min-h-11 shrink-0 items-center text-label font-bold text-woori-deep">더보기 ›</Link>
      </div>
      {home.isPending ? <div role="status" aria-label="매출을 불러오는 중이에요"><Skeleton className="h-10 w-3/5" /></div>
          : error ? <p role="alert" className="text-label text-danger">{error}</p>
            : sales && <>
              <p className="num text-[32px] font-bold text-ink">{formatSalesWon(sales.totals.salesAmount)}</p>
              <p className="text-label text-ink-sub">주문 {formatSalesCount(sales.totals.orderCount)}</p>
              {sales.totals.salesAmount == null && <p className="text-caption text-ink-sub">오늘 매출 자료를 아직 받지 못했어요. 0원이라는 뜻은 아니에요.</p>}
              <p className="text-caption text-ink-sub">{homeComparisonLabel(sales)}{sales.comparison ? ` · 차이 ${formatSalesRate(sales.comparison.salesAmount)}` : ''}</p>
              <p className="text-caption text-ink-sub">{salesReceivedLabel(sales)}</p>
              {connectionNotice && <p className="text-caption text-amber-800">{connectionNotice} <Link to="/settings/integrations" className="font-bold underline">연동 관리</Link></p>}
            </>}
      <div className="mt-1 border-t border-woori-blue/15 pt-3">
        <h3 className="text-label font-bold text-ink">매장 주소 기준 날씨 예보</h3>
        {home.isPending ? <p className="text-caption text-ink-sub">날씨를 불러오는 중이에요.</p>
          : home.isError ? <p role="alert" className="text-caption text-danger">{home.error.message}</p>
            : !data.weather.available ? <p role="alert" className="mt-1 text-caption text-danger">{homeSectionError(data.weather, '날씨를 확인하지 못했어요.')} <Link to="/settings/store" className="underline">매장 주소 확인</Link></p>
              : w ? <>
                <p className="mt-1 text-label text-ink">{w.mock ? '시연 날씨' : '기상청 예보'} · {w.label} {w.temp}{w.rain != null ? ` · 강수확률 ${w.rain}%` : ''}</p>
                <p className="mt-1 text-caption text-ink-sub">예보 시각: {homeTimestamp(weather.forecast.forecastAt)} · 발표: {homeTimestamp(weather.forecast.issuedAt)}</p>
                <p className="mt-1 text-caption text-ink-sub">예보 수집: {homeTimestamp(weather.forecast.fetchedAt)}</p>
                {w.mock && <p className="mt-1 text-caption text-amber-800">시연 데이터이며 실제 날씨가 아니에요.</p>}
              </> : <p className="text-caption text-ink-sub">예보 값이 없어요.</p>}
      </div>
      {data && <p className="mt-1 text-[11px] text-ink-sub">홈 조회 · {homeTimestamp(data.fetchedAt)}</p>}
    </section>
  )
}
