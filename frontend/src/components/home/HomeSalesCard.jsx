import { useState } from 'react'
import { Link } from 'react-router-dom'
import { RefreshCw } from 'lucide-react'
import { Skeleton } from '@/components/ui/loading'
import { useHomeSalesPreview } from '@/features/home/queries'
import { homeComparisonLabel, homeSectionError, homeTimestamp, homeSalesPreviewParams } from '@/features/home/homeModel'
import { formatCalendarDate, todayDateKey } from '@/utils/format'
import { formatSalesCount, formatSalesRate, formatSalesWon, salesConnectionNotice, salesReceivedLabel } from '@/features/sales/salesModel'
import { weatherNow } from '@/features/weather/weatherView'

// 사용자가 확인하려는 데모 판매일. 실제 오늘 날짜나 서버 시계는 변경하지 않는다.
const SAMPLE_SALES_DATE = '2026-11-23'

export default function HomeSalesCard({ home }) {
  const today = todayDateKey()
  const [date, setDate] = useState(today)
  const params = homeSalesPreviewParams(date, today)
  const isToday = date === today
  const preview = useHomeSalesPreview(date, today)
  const data = home.isError ? null : home.data
  const sales = isToday ? data?.sales.available ? data.sales.data : null : preview.isError ? null : preview.data
  const salesQuery = isToday ? home : preview
  const error = salesQuery.isError ? salesQuery.error.message : isToday && data && !data.sales.available ? homeSectionError(data.sales, '매출을 확인하지 못했어요.') : null
  const title = isToday ? '오늘 매출' : params ? `${formatCalendarDate(date)} 매출` : '매출'
  const weather = data?.weather.available ? data.weather.data : null
  const w = weatherNow(weather)
  const connectionNotice = sales ? salesConnectionNotice(sales.connections) : ''

  return (
    <section aria-labelledby="home-sales-title" className="flex min-w-0 flex-col gap-2 rounded-card bg-woori-tint p-4 md:col-start-2 md:row-start-1">
      <div className="flex items-center gap-2">
        <h2 id="home-sales-title" className="text-h2 font-bold text-ink">{title}</h2>
        <button type="button" onClick={() => salesQuery.refetch()} disabled={!params || salesQuery.isFetching} aria-label={`${title} 새로고침`} className="flex size-11 shrink-0 items-center justify-center rounded-lg text-ink-sub hover:bg-white/70 disabled:opacity-50"><RefreshCw size={18} className={salesQuery.isFetching ? 'animate-spin' : ''} /></button>
        <Link to="/sales" className="ml-auto inline-flex min-h-11 shrink-0 items-center text-label font-bold text-woori-deep">더보기 ›</Link>
      </div>
      <div className="flex flex-wrap items-center gap-2">
        <label htmlFor="home-sales-date" className="text-caption font-medium text-ink-sub">조회 날짜 (임시 확인)</label>
        <input id="home-sales-date" type="date" value={date} max={today} onChange={(event) => setDate(event.target.value)} className="h-11 min-w-0 max-w-full rounded-input border border-line bg-white px-2 text-label text-ink" />
        <button type="button" onClick={() => setDate(SAMPLE_SALES_DATE)} className="min-h-11 rounded-lg px-2 text-caption font-bold text-woori-deep hover:bg-white/70">11/23 확인</button>
        <button type="button" onClick={() => setDate(today)} disabled={isToday} className="min-h-11 rounded-lg px-2 text-caption font-bold text-woori-deep hover:bg-white/70 disabled:opacity-40">오늘로</button>
      </div>
      <p className="text-caption text-ink-sub">매출만 선택한 날짜로 조회해요. 날씨·매장 현황·캘린더의 날짜는 바뀌지 않아요.</p>
      {!isToday && params && <p role="status" className="text-caption font-bold text-woori-deep">임시 확인 중 · {date}의 판매 기록이에요.</p>}
      {!params ? <p className="text-label text-ink-sub">오늘 또는 이전의 올바른 조회 날짜를 선택해 주세요.</p>
        : salesQuery.isPending ? <div role="status" aria-label="매출을 불러오는 중이에요"><Skeleton className="h-10 w-3/5" /></div>
          : error ? <p role="alert" className="text-label text-danger">{error}</p>
            : sales && <>
              <p className="num text-[32px] font-bold text-ink">{formatSalesWon(sales.totals.salesAmount)}</p>
              <p className="text-label text-ink-sub">주문 {formatSalesCount(sales.totals.orderCount)}</p>
              {sales.totals.salesAmount == null && <p className="text-caption text-ink-sub">{isToday ? '오늘' : '선택한 날짜의'} 매출 자료를 아직 받지 못했어요. 0원이라는 뜻은 아니에요.</p>}
              <p className="text-caption text-ink-sub">{homeComparisonLabel(sales, { isToday })}{sales.comparison ? ` · 차이 ${formatSalesRate(sales.comparison.salesAmount)}` : ''}</p>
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
